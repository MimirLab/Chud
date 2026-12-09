package app.chud.android

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import app.chud.core.AsyncQuestionRequest
import app.chud.core.PendingQuestions
import app.chud.core.QuestionReply

internal class QuestionFormState(request: AsyncQuestionRequest) {
    var expanded by mutableStateOf(true)
    var index by mutableStateOf(0)
    var reviewed by mutableStateOf(request)
    var choices by mutableStateOf<Map<String, String>>(emptyMap())
    var text by mutableStateOf<Map<String, String>>(emptyMap())
    var custom by mutableStateOf<Set<String>>(emptySet())
}

@Composable
internal fun NativeQuestions(
    pending: PendingQuestions,
    form: QuestionFormState,
    canSend: Boolean,
    taskModel: String?,
    refresh: () -> Unit,
    send: (QuestionReply) -> Unit,
) {
    val request = pending.request
    val questions = pending.unanswered
    if (questions.isEmpty()) return
    val question = questions[form.index.coerceIn(0, questions.lastIndex)]
    val changed = form.reviewed != request
    fun isCustom(id: String) = id in form.custom || request.questions.first { it.id == id }.options.let {
        it.isEmpty() || (form.choices[id] != null && form.choices[id] !in it)
    }
    fun answer(id: String) = if (isCustom(id)) form.text[id] ?: form.choices[id].orEmpty() else form.choices[id].orEmpty()
    val values = questions.associate { it.id to answer(it.id) }.filterValues(String::isNotBlank)
    Surface(Modifier.fillMaxWidth().then(if (form.expanded) Modifier.imePadding() else Modifier)
        .padding(horizontal = 10.dp, vertical = 6.dp).testTag("native_questions"),
        color = MaterialTheme.colorScheme.surfaceContainer, shape = RoundedCornerShape(18.dp)) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(Modifier.fillMaxWidth()) {
                TextButton(onClick = { form.expanded = !form.expanded }, Modifier.weight(1f)) {
                    Text(if (form.expanded) "Question ${form.index.coerceIn(0, questions.lastIndex) + 1} of ${questions.size}" else "Answer ChatGPT’s question")
                }
                if (form.expanded) TextButton(onClick = { form.expanded = false }) { Text("Message instead") }
            }
            if (form.expanded) {
                Column(Modifier.fillMaxWidth().weight(1f, fill = false).heightIn(max = 240.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    taskModel?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                    Text(question.title, style = MaterialTheme.typography.titleSmall)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        for (option in question.options) FilterChip(selected = !isCustom(question.id) && form.choices[question.id] == option,
                            onClick = { form.choices = form.choices + (question.id to option); form.custom = form.custom - question.id },
                            label = { Text(option) }, modifier = Modifier.testTag("question_option_${question.id}_$option"))
                    }
                    if (isCustom(question.id)) OutlinedTextField(
                        value = answer(question.id), onValueChange = { form.text = form.text + (question.id to it) },
                        label = { Text("Your answer") }, modifier = Modifier.fillMaxWidth().testTag("question_answer"), maxLines = 4,
                    ) else TextButton(onClick = { form.custom = form.custom + question.id }) { Text("Write an answer") }
                    if (changed) {
                        Text("ChatGPT updated these questions. Your answers are still here.", color = MaterialTheme.colorScheme.error)
                        TextButton(onClick = { form.reviewed = request }) { Text("Review updated questions") }
                    }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Row {
                        if (questions.size > 1) {
                            TextButton(onClick = { form.index = (form.index - 1).coerceAtLeast(0) }, enabled = form.index > 0) { Text("Previous") }
                            TextButton(onClick = { form.index = (form.index + 1).coerceAtMost(questions.lastIndex) }, enabled = form.index < questions.lastIndex) { Text("Next") }
                        }
                        TextButton(onClick = refresh) { Text("Refresh") }
                    }
                    Button(onClick = { send(QuestionReply.fromAnswers(request, values)) }, enabled = canSend && !changed && values.isNotEmpty(),
                        modifier = Modifier.testTag("send_question_answers")) { Text(if (values.size > 1) "Send answers" else "Send answer") }
                }
            }
        }
    }
}
