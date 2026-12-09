// Shared request contract. Provider payloads stay in the browser; native gets only usable controls.
(input) => {
    const {hints, model, project, workMode, temporary, capabilities} = input;
    const known = new Set(["picture_v2", "search", "note", "tatertot", "cme", "tasks"]);
    const capability = {picture_v2: "chatgpt.image-generation", cme: "chatgpt.cme"};
    const list = value => Array.isArray(value) && value.every(item => typeof item === "string");
    if (!Array.isArray(hints) || !model || typeof model.slug !== "string" || typeof workMode !== "boolean" || typeof temporary !== "boolean" ||
        model.enabled_tools != null && !list(model.enabled_tools)) throw {code: -2};
    const seen = new Set(), result = [];
    for (const hint of hints) {
        if (!known.has(hint?.system_hint)) continue;
        const id = hint.system_hint;
        if (seen.has(id) || typeof hint.name !== "string" || !hint.name.trim() ||
            hint.action_label != null && typeof hint.action_label !== "string" || hint.description != null && typeof hint.description !== "string" ||
            !list(hint.required_features) || !list(hint.required_models) || !list(hint.required_conversation_modes) ||
            hint.surfaces != null && !list(hint.surfaces)) throw {code: -2};
        seen.add(id);
        let unavailable = null;
        const requiredCapability = capability[id];
        if (requiredCapability != null && capabilities?.[requiredCapability] !== true || hint.disabled === true || hint.enabled === false) unavailable = "account";
        else if (temporary && (hint.allow_in_temporary_chat !== true || hint.requires_personalization === true && input.temporaryPersonalization !== true)) unavailable = "temporary";
        // The first-party Work command catalogue does not apply the Chat model/conversation gate.
        else if (!workMode) {
            if (hint.surfaces != null && !hint.surfaces.includes("chat") || hint.required_conversation_modes.length &&
                !hint.required_conversation_modes.includes(project ? "gizmo_interaction" : "primary_assistant")) unavailable = "mode";
            else if (model.enabled_tools != null && !hint.required_features.every(feature => model.enabled_tools.includes(feature)) ||
                hint.required_models.length && !hint.required_models.includes(model.slug)) unavailable = "model";
        }
        result.push({id, title: hint.action_label?.trim() || hint.name, description: hint.description ?? null, available: unavailable == null, unavailable});
    }
    return result;
}
