package app.airnox.vault.ui.components

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import app.airnox.vault.ui.theme.Dimens
import app.airnox.vault.ui.theme.AirNoxTheme

/** Labeled one-line outlined text field. */
@Composable
fun LabeledTextField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        label = { Text(label) },
        singleLine = true,
        shape = RoundedCornerShape(Dimens.radiusButton),
        modifier = modifier.fillMaxWidth(),
    )
}

/** A checkbox the user must tick to ACKNOWLEDGE something, with the statement beside it. */
@Composable
fun AcknowledgeRow(
    text: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .toggleable(value = checked, role = Role.Checkbox, onValueChange = onCheckedChange)
            .semantics(mergeDescendants = true) {},
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(
            checked = checked,
            onCheckedChange = null, // the ROW owns the click, so the box is not a second target
            colors = CheckboxDefaults.colors(
                checkedColor = AirNoxTheme.colors.danger,
            ),
        )
        Text(
            text,
            style = MaterialTheme.typography.bodyMedium,
            color = AirNoxTheme.colors.textPrimary,
            modifier = Modifier.padding(start = Dimens.listGap).weight(1f),
        )
    }
}
