package com.hbcao.rcode.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.BasicAlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp

/** Gap between the name field and its inline error text. */
private val NAME_INPUT_ERROR_GAP_DP = 4.dp

/**
 * Shared single-field name dialog used by tab naming and workspace file operations.
 *
 * The dialog keeps the New file visual language: rounded surface, large title, one
 * focused outlined field with inline error text, and two equal-width text buttons.
 * Callers supply their own strings and test tags so existing entry points keep their
 * public test contract.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun NameInputDialog(
    title: String,
    label: String,
    value: String,
    onValueChange: (String) -> Unit,
    errorText: String?,
    confirmEnabled: Boolean,
    confirmText: String,
    cancelText: String,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
    dialogTag: String,
    inputTag: String,
    confirmTag: String,
    cancelTag: String,
    errorTag: String? = null,
) {
    val focusRequester = remember { FocusRequester() }

    LaunchedEffect(Unit) {
        focusRequester.requestFocus()
    }

    BasicAlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag(dialogTag),
    ) {
        Surface(
            shape = RoundedCornerShape(10.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            tonalElevation = 6.dp,
        ) {
            Column(
                modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 8.dp),
            ) {
                Text(
                    title,
                    style = MaterialTheme.typography.titleLarge,
                )

                Spacer(modifier = Modifier.height(8.dp))

                Column {
                    OutlinedTextField(
                        value = value,
                        onValueChange = onValueChange,
                        label = { Text(label) },
                        singleLine = true,
                        isError = errorText != null,
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .focusRequester(focusRequester)
                                .testTag(inputTag),
                    )
                    if (errorText != null) {
                        Text(
                            text = errorText,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                            modifier =
                                Modifier
                                    .padding(top = NAME_INPUT_ERROR_GAP_DP)
                                    .then(if (errorTag != null) Modifier.testTag(errorTag) else Modifier),
                        )
                    }
                }

                Row {
                    TextButton(
                        onClick = onDismiss,
                        colors =
                            ButtonDefaults.textButtonColors(
                                contentColor = MaterialTheme.colorScheme.onSurface,
                            ),
                        modifier = Modifier.weight(1f).testTag(cancelTag),
                    ) {
                        Text(cancelText)
                    }

                    TextButton(
                        onClick = onConfirm,
                        enabled = confirmEnabled,
                        colors =
                            ButtonDefaults.textButtonColors(
                                contentColor = MaterialTheme.colorScheme.onSurface,
                            ),
                        modifier = Modifier.weight(1f).testTag(confirmTag),
                    ) {
                        Text(confirmText)
                    }
                }
            }
        }
    }
}
