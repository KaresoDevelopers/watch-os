package com.kareso.jarvis.watch

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.wear.compose.material3.Button
import androidx.wear.compose.material3.ButtonDefaults
import androidx.wear.compose.material3.OutlinedButton
import androidx.wear.compose.material3.Text

private val Cyan = Color(0xFF67E8F9)
private val Amber = Color(0xFFFFC266)
private val Surface = Color(0xFF080D14)

@Composable
internal fun JarvisScreen(
    state: AssistantUiState,
    onTalk: () -> Unit,
    onSubmitQuestion: (String) -> Unit,
    onClearActivity: () -> Unit,
    onToggleSpeech: () -> Unit,
) {
    var panel by rememberSaveable { mutableStateOf(AssistantPanel.HOME) }
    var input by rememberSaveable { mutableStateOf("") }
    val focusRequester = remember { FocusRequester() }
    val keyboardController = LocalSoftwareKeyboardController.current
    val scrollState = rememberScrollState()
    val statusText = when (state.phase) {
        AssistantPhase.READY -> when (state.gatewayStatus) {
            "setup_required" -> "GEMINI SETUP REQUIRED • PHONE"
            "quota_paused" -> "GEMINI PAUSED • PHONE"
            "cloud_disabled" -> "GEMINI OFF • PHONE"
            "mock" -> "MOCK MODE • PHONE"
            "ready" -> "FIREBASE CONFIG • PHONE"
            else -> if (state.phoneConnected) "PHONE CONNECTED" else "PHONE DISCONNECTED"
        }
        AssistantPhase.LISTENING -> "LISTENING • MIC ACTIVE"
        AssistantPhase.THINKING -> "THINKING • PHONE REQUEST"
        AssistantPhase.SPEAKING -> "SPEAKING"
        AssistantPhase.ERROR -> "NEEDS ATTENTION"
        AssistantPhase.DISCONNECTED -> "PHONE DISCONNECTED"
    }
    val statusColor = when (state.phase) {
        AssistantPhase.ERROR,
        AssistantPhase.DISCONNECTED,
        -> Amber
        else -> Cyan
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Surface)
            .verticalScroll(scrollState)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = "COMPADRE",
            color = Cyan,
            fontSize = 17.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = 3.sp,
        )
        Text(
            text = statusText,
            color = statusColor,
            fontSize = 10.sp,
            textAlign = TextAlign.Center,
            fontWeight = FontWeight.SemiBold,
        )

        if (panel == AssistantPanel.HOME) {
            Button(
                onClick = onTalk,
                enabled = state.phase != AssistantPhase.THINKING &&
                    state.phase != AssistantPhase.SPEAKING,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 60.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (state.phase == AssistantPhase.LISTENING) {
                        Color(0xFF9E3D3D)
                    } else {
                        Color(0xFF063D4B)
                    },
                ),
                border = BorderStroke(1.dp, Cyan),
            ) {
                Text(
                    text = if (state.phase == AssistantPhase.LISTENING) "STOP" else "TAP TO TALK",
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold,
                    color = Color.White,
                )
            }
            if (state.partialTranscript.isNotBlank()) {
                Text(
                    text = state.partialTranscript,
                    color = Color.White,
                    fontSize = 12.sp,
                    textAlign = TextAlign.Center,
                )
            }

            BasicTextField(
                value = input,
                onValueChange = { input = it.take(2_000) },
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 42.dp)
                    .padding(horizontal = 6.dp)
                    .focusRequester(focusRequester),
                textStyle = TextStyle(color = Color.White, fontSize = 13.sp),
                decorationBox = { innerTextField ->
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(8.dp),
                    ) {
                        if (input.isEmpty()) {
                            Text("Type a question…", color = Color.LightGray, fontSize = 12.sp)
                        }
                        innerTextField()
                    }
                },
            )
            Button(
                onClick = {
                    val question = input.trim()
                    if (question.isNotEmpty()) {
                        onSubmitQuestion(question)
                        input = ""
                    }
                },
                enabled = input.isNotBlank() &&
                    state.phase != AssistantPhase.THINKING &&
                    state.phase != AssistantPhase.SPEAKING,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("ASK GEMINI")
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                OutlinedButton(
                    onClick = {
                        focusRequester.requestFocus()
                        keyboardController?.show()
                    },
                    modifier = Modifier.weight(1f),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = Color.Transparent,
                        contentColor = Cyan,
                    ),
                    border = BorderStroke(1.dp, Cyan),
                ) {
                    Text("ASK", fontSize = 10.sp)
                }
                OutlinedButton(
                    onClick = { panel = AssistantPanel.REMINDER },
                    modifier = Modifier.weight(1f),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = Color.Transparent,
                        contentColor = Amber,
                    ),
                    border = BorderStroke(1.dp, Amber),
                ) {
                    Text("REMIND", fontSize = 10.sp, color = Amber)
                }
                OutlinedButton(
                    onClick = { panel = AssistantPanel.RECENT },
                    modifier = Modifier.weight(1f),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = Color.Transparent,
                        contentColor = Cyan,
                    ),
                    border = BorderStroke(1.dp, Cyan),
                ) {
                    Text("RECENT", fontSize = 10.sp)
                }
            }

            if (state.latestQuestion.isNotBlank()) {
                Text(
                    text = "YOU • ${state.latestQuestion}",
                    color = Color.LightGray,
                    fontSize = 10.sp,
                    textAlign = TextAlign.Center,
                )
            }
            Text(
                text = state.answer,
                color = if (state.phase == AssistantPhase.ERROR) Amber else Color.White,
                fontSize = 13.sp,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(vertical = 4.dp),
            )
            OutlinedButton(
                onClick = onToggleSpeech,
                modifier = Modifier.fillMaxWidth(),
                border = BorderStroke(1.dp, Color.DarkGray),
            ) {
                Text(if (state.speechEnabled) "VOICE REPLIES ON" else "VOICE REPLIES OFF", fontSize = 10.sp)
            }
            Text(
                text = "Voice audio may be sent to Android speech recognition. Compadre does not save raw audio.",
                color = Color.LightGray,
                fontSize = 9.sp,
                textAlign = TextAlign.Center,
            )
            Text(
                text = "Transcript and typed prompts go to Gemini through the phone when configured. Replies are not saved.",
                color = Color.LightGray,
                fontSize = 9.sp,
                textAlign = TextAlign.Center,
            )
        } else {
            OutlinedButton(
                onClick = { panel = AssistantPanel.HOME },
                modifier = Modifier.fillMaxWidth(),
                border = BorderStroke(1.dp, Cyan),
            ) {
                Text("BACK")
            }
            when (panel) {
                AssistantPanel.REMINDER -> {
                    Text("REMINDERS", color = Amber, fontWeight = FontWeight.Bold)
                    Text(
                        "Reminder scheduling is not connected yet. No alarm or reminder has been set.",
                        color = Color.White,
                        fontSize = 13.sp,
                        textAlign = TextAlign.Center,
                    )
                    Text(
                        "This needs a local scheduler, notification permission, and clear confirmation before it can be enabled.",
                        color = Color.LightGray,
                        fontSize = 10.sp,
                        textAlign = TextAlign.Center,
                    )
                }
                AssistantPanel.RECENT -> {
                    Text("RECENT • THIS SESSION ONLY", color = Cyan, fontWeight = FontWeight.Bold)
                    if (state.activity.isEmpty()) {
                        Text("No replies yet.", color = Color.LightGray, fontSize = 12.sp)
                    } else {
                        state.activity.forEach { entry ->
                            Text(
                                text = "YOU  ${entry.question}\n${if (entry.isMock) "MOCK • " else "COMPADRE • "}${entry.answer}",
                                color = Color.White,
                                fontSize = 11.sp,
                                textAlign = TextAlign.Start,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 4.dp),
                            )
                        }
                    }
                    OutlinedButton(
                        onClick = onClearActivity,
                        modifier = Modifier.fillMaxWidth(),
                        border = BorderStroke(1.dp, Amber),
                    ) {
                        Text("CLEAR RECENT", color = Amber)
                    }
                }
                AssistantPanel.HOME -> Unit
            }
        }
    }
}
