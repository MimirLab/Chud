#include "decision_session.hpp"

#include <llama.h>

#include <algorithm>
#include <cmath>
#include <limits>
#include <set>
#include <stdexcept>

namespace chud {
namespace {

using Model = std::unique_ptr<llama_model, decltype(&llama_model_free)>;
using Adapter = std::unique_ptr<llama_adapter_lora, decltype(&llama_adapter_lora_free)>;
using Context = std::unique_ptr<llama_context, decltype(&llama_free)>;

// Keep backend lifetime outside the model, adapter, and context it serves.
struct Backend {
    Backend() { llama_backend_init(); }
    ~Backend() { llama_backend_free(); }
};

std::vector<llama_token> tokenize(const llama_vocab * vocab, const std::string & text,
                                  bool add_special, bool parse_special) {
    if (text.empty() || text.size() > std::numeric_limits<std::int32_t>::max()) {
        throw std::invalid_argument("Invalid tokenizer input size");
    }
    const auto length = static_cast<std::int32_t>(text.size());
    const auto needed = llama_tokenize(vocab, text.data(), length, nullptr, 0,
                                      add_special, parse_special);
    if (needed >= 0 || needed == std::numeric_limits<std::int32_t>::min()) {
        throw std::runtime_error("Tokenizer could not size the input");
    }
    std::vector<llama_token> tokens(-needed);
    const auto count = llama_tokenize(vocab, text.data(), length, tokens.data(), -needed,
                                     add_special, parse_special);
    if (count != -needed) throw std::runtime_error("Tokenizer returned an inconsistent length");
    return tokens;
}

llama_token single_token(const llama_vocab * vocab, const std::string & form) {
    auto ids = tokenize(vocab, form, false, false);
    if (ids.size() != 1 || llama_vocab_is_control(vocab, ids.front())) {
        throw std::invalid_argument("An answer form must be one ordinary token");
    }
    std::vector<char> piece(form.size());
    const auto size = llama_token_to_piece(vocab, ids.front(), piece.data(),
                                          static_cast<std::int32_t>(piece.size()), 0, false);
    if (size < 0 || std::string(piece.data(), static_cast<std::size_t>(size)) != form) {
        throw std::invalid_argument("Answer token does not round-trip to its declared form");
    }
    return ids.front();
}

double logsumexp(const std::vector<double> & logits) {
    const double peak = *std::max_element(logits.begin(), logits.end());
    double mass = 0.0;
    for (const auto value : logits) {
        if (!std::isfinite(value)) throw std::runtime_error("The runtime returned a non-finite score");
        mass += std::exp(value - peak);
    }
    return peak + std::log(mass);
}

} // namespace

struct DecisionSession::State {
    Backend backend;
    Model model{nullptr, llama_model_free};
    Adapter adapter{nullptr, llama_adapter_lora_free};
    Context context{nullptr, llama_free};
};

DecisionSession::DecisionSession(const std::string & model_path, const std::string & adapter_path,
                                 std::uint32_t context_tokens, std::int32_t threads)
    : state_(std::make_unique<State>()) {
    if (context_tokens == 0 || threads < 1) throw std::invalid_argument("Invalid runtime dimensions");
    auto model_parameters = llama_model_default_params();
    model_parameters.n_gpu_layers = 0;
    model_parameters.load_mode = LLAMA_LOAD_MODE_MMAP;
    model_parameters.load_mtp = false;
    state_->model.reset(llama_model_load_from_file(model_path.c_str(), model_parameters));
    if (!state_->model) throw std::runtime_error("Packed base did not load");
    if (!llama_model_is_hybrid(state_->model.get())) throw std::runtime_error("Expected hybrid base architecture");
    if (context_tokens > llama_model_n_ctx_train(state_->model.get())) {
        throw std::invalid_argument("Requested context exceeds the model's native context");
    }
    state_->adapter.reset(llama_adapter_lora_init(state_->model.get(), adapter_path.c_str()));
    if (!state_->adapter) throw std::runtime_error("Decision adapter did not load against this base");

    auto context_parameters = llama_context_default_params();
    context_parameters.n_ctx = context_tokens;
    context_parameters.n_seq_max = 1;
    context_parameters.n_batch = std::min<std::uint32_t>(context_tokens, 256);
    context_parameters.n_ubatch = std::min<std::uint32_t>(context_parameters.n_batch, 128);
    context_parameters.n_threads = threads;
    context_parameters.n_threads_batch = threads;
    context_parameters.type_k = GGML_TYPE_F16;
    context_parameters.type_v = GGML_TYPE_F16;
    context_parameters.offload_kqv = false;
    context_parameters.op_offload = false;
    state_->context.reset(llama_init_from_model(state_->model.get(), context_parameters));
    if (!state_->context) throw std::runtime_error("Native decision context did not open");
}

DecisionSession::~DecisionSession() = default;

DecisionScores DecisionSession::score(const std::string & rendered_prompt,
                                      const std::vector<DecisionOption> & options,
                                      bool adapter_enabled, double temperature) {
    if (options.size() < 2 || !std::isfinite(temperature) || temperature <= 0) {
        throw std::invalid_argument("Options and a positive finite temperature are required");
    }
    const auto * vocab = llama_model_get_vocab(state_->model.get());
    auto prompt = tokenize(vocab, rendered_prompt, true, true);
    if (prompt.size() > llama_n_ctx(state_->context.get())) {
        throw std::invalid_argument("The whole decision prompt does not fit the selected context");
    }

    DecisionScores result{prompt.size(), {}};
    std::set<std::string> code_ids;
    std::set<llama_token> used_tokens;
    for (const auto & option : options) {
        if (option.code.empty() || !code_ids.insert(option.code).second || option.token_forms.empty()) {
            throw std::invalid_argument("Options must have unique codes and at least one token form");
        }
        OptionScore score{option.code, {}, {}, 0.0, 0.0};
        for (const auto & form : option.token_forms) {
            const auto id = single_token(vocab, form);
            if (!used_tokens.insert(id).second) throw std::invalid_argument("Answer tokens overlap");
            score.token_ids.push_back(id);
        }
        result.options.push_back(std::move(score));
    }

    auto * context = state_->context.get();
    // Reset both KV and hybrid recurrent state before applying a new job's scale.
    llama_memory_clear(llama_get_memory(context), true);
    auto * adapter = state_->adapter.get();
    float scale = adapter_enabled ? 1.0f : 0.0f;
    if (llama_set_adapters_lora(context, &adapter, 1, &scale) != 0) {
        throw std::runtime_error("Could not select the requested adapter scale");
    }
    const auto batch_size = static_cast<std::size_t>(llama_n_batch(context));
    for (std::size_t offset = 0; offset < prompt.size(); offset += batch_size) {
        const auto count = static_cast<std::int32_t>(std::min(batch_size, prompt.size() - offset));
        auto batch = llama_batch_get_one(prompt.data() + offset, count);
        if (llama_decode(context, batch) != 0) throw std::runtime_error("Decision prefill failed");
    }
    const auto * logits = llama_get_logits_ith(context, -1);
    if (!logits) throw std::runtime_error("First answer logits were unavailable");

    std::vector<double> option_logits;
    for (auto & option : result.options) {
        for (const auto id : option.token_ids) option.token_logits.push_back(logits[id]);
        option.pooled_logit = logsumexp(option.token_logits);
        option_logits.push_back(option.pooled_logit / temperature);
    }
    const double total = logsumexp(option_logits);
    for (std::size_t i = 0; i < result.options.size(); i++) {
        result.options[i].probability = std::exp(option_logits[i] - total);
    }
    return result;
}

std::uint64_t DecisionSession::weight_bytes() const { return llama_model_size(state_->model.get()); }
std::uint64_t DecisionSession::parameter_count() const { return llama_model_n_params(state_->model.get()); }
std::uint32_t DecisionSession::context_tokens() const { return llama_n_ctx(state_->context.get()); }

} // namespace chud
