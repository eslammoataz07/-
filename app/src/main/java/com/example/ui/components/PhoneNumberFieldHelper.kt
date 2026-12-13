package com.example.ui.components

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.util.PhoneNumberFormatter

/**
 * Reusable helper displayed below phone input fields in Customer, Supplier, and Order dialogs.
 * Shows the localization hint plus a live international WhatsApp preview (e.g. "+20 10 1234 5678")
 * or a clear validation warning when the entered phone cannot be formatted.
 */
@Composable
fun PhoneNumberHintAndPreview(
    rawPhone: String,
    defaultCountryCode: String,
    modifier: Modifier = Modifier,
    previewTestTag: String? = null
) {
    val trimmed = rawPhone.trim()
    val preview = remember(trimmed, defaultCountryCode) {
        if (trimmed.isEmpty()) null else PhoneNumberFormatter.formatForDisplay(trimmed, defaultCountryCode)
    }

    Column(modifier = modifier.fillMaxWidth()) {
        Text(
            text = "اكتب الرقم المحلي وسيضيف التطبيق كود الدولة ($defaultCountryCode) تلقائياً، أو اكتب + والكود للأرقام الدولية",
            fontSize = 11.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            lineHeight = 15.sp
        )
        if (trimmed.isNotEmpty()) {
            Spacer(modifier = Modifier.height(2.dp))
            if (preview != null) {
                Text(
                    text = "معاينة واتساب: $preview",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = Color(0xFF1B5E20),
                    modifier = if (previewTestTag != null) Modifier.testTag(previewTestTag) else Modifier
                )
            } else {
                Text(
                    text = PhoneNumberFormatter.INVALID_PHONE_MESSAGE_AR,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.error,
                    modifier = if (previewTestTag != null) Modifier.testTag(previewTestTag) else Modifier
                )
            }
        }
    }
}
