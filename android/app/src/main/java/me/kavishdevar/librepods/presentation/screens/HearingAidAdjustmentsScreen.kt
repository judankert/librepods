/*
    LibrePods - AirPods liberated from Apple’s ecosystem
    Copyright (C) 2025 LibrePods contributors

    This program is free software: you can redistribute it and/or modify
    it under the terms of the GNU General Public License as published by
    the Free Software Foundation, either version 3 of the License, or
    any later version.

    This program is distributed in the hope that it will be useful,
    but WITHOUT ANY WARRANTY; without even the implied warranty of
    MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
    GNU General Public License for more details.

    You should have received a copy of the GNU General Public License
    along with this program.  If not, see <https://www.gnu.org/licenses/>.
*/

package me.kavishdevar.librepods.presentation.screens

import android.annotation.SuppressLint
import android.util.Log
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import dev.chrisbanes.haze.materials.ExperimentalHazeMaterialsApi
import kotlinx.coroutines.delay
import me.kavishdevar.librepods.R
import me.kavishdevar.librepods.bluetooth.AACPManager
import me.kavishdevar.librepods.data.HearingAidSettings
import me.kavishdevar.librepods.data.AttSettingsEdit
import me.kavishdevar.librepods.data.peerEnabled
import me.kavishdevar.librepods.data.parseHearingAidSettingsResponse
import me.kavishdevar.librepods.data.sendHearingAidSettings
import me.kavishdevar.librepods.presentation.components.StyledSlider

import me.kavishdevar.librepods.presentation.components.StyledToggle
import me.kavishdevar.librepods.presentation.theme.DesignSystem
import me.kavishdevar.librepods.presentation.theme.LocalDesignSystem
import me.kavishdevar.librepods.presentation.viewmodel.AirPodsViewModel
import kotlin.io.encoding.ExperimentalEncodingApi

private const val TAG = "HearingAidAdjustments"

@SuppressLint("DefaultLocale")
@ExperimentalHazeMaterialsApi
@OptIn(ExperimentalMaterial3Api::class, ExperimentalEncodingApi::class)
@Composable
fun HearingAidAdjustmentsScreen(viewModel: AirPodsViewModel) {
    val verticalScrollState = rememberScrollState()
    val state by viewModel.uiState.collectAsState()
    LaunchedEffect(viewModel, state.isLocallyConnected) { viewModel.requestAttSettings() }

    val generation = state.attGeneration
    val ready = state.attReady
    val userEdit = remember { mutableStateOf<AttSettingsEdit?>(null) }
    val submittedEdit = remember { mutableStateOf<AttSettingsEdit?>(null) }
    fun markEdited() {
        userEdit.value = AttSettingsEdit(generation, (userEdit.value?.revision ?: 0) + 1)
    }

    val amplificationSliderValue = rememberSaveable { mutableFloatStateOf(0.5f) }
    val balanceSliderValue = rememberSaveable { mutableFloatStateOf(0.5f) }
    val toneSliderValue = rememberSaveable { mutableFloatStateOf(0.5f) }
    val ambientNoiseReductionSliderValue = rememberSaveable { mutableFloatStateOf(0.0f) }
    val conversationBoostEnabled = rememberSaveable { mutableStateOf(false) }
    val leftEQ = rememberSaveable { mutableStateOf(FloatArray(8)) }
    val rightEQ = rememberSaveable { mutableStateOf(FloatArray(8)) }
    val ownVoiceAmplification = rememberSaveable { mutableFloatStateOf(0.5f) }

    val initialized = remember { mutableStateOf(false) }

    val hearingAidSettings = remember { mutableStateOf(
        HearingAidSettings(
            leftEQ = leftEQ.value,
            rightEQ = rightEQ.value,
            leftAmplification = 0f,
            rightAmplification = 0f,
            leftTone = 0f,
            rightTone = 0f,
            leftConversationBoost = false,
            rightConversationBoost = false,
            leftAmbientNoiseReduction = 0f,
            rightAmbientNoiseReduction = 0f,
            netAmplification = 0f,
            balance = 0f,
            ownVoiceAmplification = 0f
        )
    ) }

    LaunchedEffect(state.hearingAidData, generation, ready, state.attWriteInProgress) {
        if (!ready) {
            initialized.value = false
            return@LaunchedEffect
        }
        // A readback of an earlier queued edit must not replace a newer local edit.
        if (state.attWriteInProgress) return@LaunchedEffect
        if (userEdit.value?.generation == generation &&
            (userEdit.value?.revision ?: 0) > (submittedEdit.value?.revision ?: 0)) return@LaunchedEffect
        initialized.value = parseHearingAidSettingsResponse(state.hearingAidData) != null
        parseHearingAidSettingsResponse(state.hearingAidData)?.let { parsed ->
            amplificationSliderValue.floatValue = parsed.netAmplification
            balanceSliderValue.floatValue = parsed.balance
            toneSliderValue.floatValue = parsed.leftTone
            ambientNoiseReductionSliderValue.floatValue = parsed.leftAmbientNoiseReduction
            conversationBoostEnabled.value = parsed.leftConversationBoost
            leftEQ.value = parsed.leftEQ.copyOf()
            rightEQ.value = parsed.rightEQ.copyOf()
            ownVoiceAmplification.floatValue = parsed.ownVoiceAmplification
            initialized.value = true
        }
    }

    // Only a user edit can initiate a write; reads/notifications must not echo.
    LaunchedEffect(userEdit.value, generation, ready) {
        if (userEdit.value?.canSend(generation, ready, initialized.value) != true) return@LaunchedEffect
        hearingAidSettings.value = HearingAidSettings(
            leftEQ = leftEQ.value,
            rightEQ = rightEQ.value,
            leftAmplification = amplificationSliderValue.floatValue + if (balanceSliderValue.floatValue < 0) -balanceSliderValue.floatValue else 0f,
            rightAmplification = amplificationSliderValue.floatValue + if (balanceSliderValue.floatValue > 0) balanceSliderValue.floatValue else 0f,
            leftTone = toneSliderValue.floatValue,
            rightTone = toneSliderValue.floatValue,
            leftConversationBoost = conversationBoostEnabled.value,
            rightConversationBoost = conversationBoostEnabled.value,
            leftAmbientNoiseReduction = ambientNoiseReductionSliderValue.floatValue,
            rightAmbientNoiseReduction = ambientNoiseReductionSliderValue.floatValue,
            netAmplification = amplificationSliderValue.floatValue,
            balance = balanceSliderValue.floatValue,
            ownVoiceAmplification = ownVoiceAmplification.floatValue
        )
        val settings = hearingAidSettings.value
        val edit = userEdit.value
        val currentData = state.hearingAidData.copyOf()
        delay(100)
        submittedEdit.value = edit
        Log.d(TAG, "event=user_edit sid=$generation length=${currentData.size}")
        sendHearingAidSettings(currentData, settings) { handle, value ->
            viewModel.setATTCharacteristicValue(handle, value, generation)
        }
    }

    val m3eEnabled = LocalDesignSystem.current == DesignSystem.Material
    val topPadding = if (m3eEnabled) 0.dp else WindowInsets.statusBars.asPaddingValues().calculateTopPadding() + 84.dp
    val bottomPadding = if (m3eEnabled) 0.dp else WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding() + 12.dp

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.surfaceContainer)
            .verticalScroll(verticalScrollState)
            .padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Spacer(modifier = Modifier.height(topPadding))
        state.hearingReadbackMessage?.takeIf { it.isNotBlank() }?.let { message ->
            Text(text = message, style = MaterialTheme.typography.bodySmall)
        }
        if (!ready || !initialized.value || state.attError != null) {
            Text(
                text = state.attError ?: stringResource(R.string.att_settings_loading),
                style = MaterialTheme.typography.bodyMedium
            )
        }
        if (!ready || state.attError != null) {
            TextButton(onClick = { viewModel.requestAttSettings() }) {
                Text(stringResource(R.string.att_settings_retry))
            }
        }

        StyledSlider(
            label = stringResource(R.string.amplification),
            enabled = ready && initialized.value,
            valueRange = -1f..1f,
            value = amplificationSliderValue.floatValue,
            onValueChange = {
                amplificationSliderValue.floatValue = it
                markEdited()
            },
            startIcon = "􀊥",
            endIcon = "􀊩",
            independent = true,
        )

        StyledToggle(
            label = stringResource(R.string.swipe_to_control_amplification),
            checked = state.swipeAmplificationOperation.requestedTarget ?: (peerEnabled(state.controlStates[AACPManager.Companion.ControlCommandIdentifiers.HPS_GAIN_SWIPE]) == true),
            stateKnown = state.swipeAmplificationOperation.requestedTarget != null || peerEnabled(state.controlStates[AACPManager.Companion.ControlCommandIdentifiers.HPS_GAIN_SWIPE]) != null,
            enabled = state.isLocallyConnected && !state.swipeAmplificationOperation.pending,
            onCheckedChange = { viewModel.requestSwipeAmplification(it) },
            description = stringResource(R.string.swipe_amplification_description)
        )
        hearingControlDiagnostic(state.swipeAmplificationOperation.outcome, swipe = true)?.let { message ->
            Text(text = message, style = MaterialTheme.typography.bodySmall)
        }

        StyledSlider(
            label = stringResource(R.string.balance),
            enabled = ready && initialized.value,
            valueRange = -1f..1f,
            value = balanceSliderValue.floatValue,
            onValueChange = {
                balanceSliderValue.floatValue = it
                markEdited()
            },
            snapPoints = listOf(-1f, 0f, 1f),
            startLabel = stringResource(R.string.left),
            endLabel = stringResource(R.string.right),
            independent = true,
        )

        StyledSlider(
            label = stringResource(R.string.tone),
            enabled = ready && initialized.value,
            valueRange = -1f..1f,
            value = toneSliderValue.floatValue,
            onValueChange = {
                toneSliderValue.floatValue = it
                markEdited()
            },
            startLabel = stringResource(R.string.darker),
            endLabel = stringResource(R.string.brighter),
            independent = true,
        )

        StyledSlider(
            label = stringResource(R.string.ambient_noise_reduction),
            enabled = ready && initialized.value,
            valueRange = 0f..1f,
            value = ambientNoiseReductionSliderValue.floatValue,
            onValueChange = {
                ambientNoiseReductionSliderValue.floatValue = it
                markEdited()
            },
            startLabel = stringResource(R.string.less),
            endLabel = stringResource(R.string.more),
            independent = true,
        )

        StyledToggle(
            label = stringResource(R.string.conversation_boost),
            enabled = ready && initialized.value,
            checked = conversationBoostEnabled.value,
            onCheckedChange = { conversationBoostEnabled.value = it; markEdited() },
            description = stringResource(R.string.conversation_boost_description)
        )

        Spacer(modifier = Modifier.height(bottomPadding))
    }
}
