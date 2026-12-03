package com.example.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.ui.navigation.AppScreen

data class MoreMenuItem(
    val title: String,
    val subtitle: String,
    val icon: ImageVector,
    val color: Color,
    val destination: AppScreen
)

fun getMoreMenuItemsForUser(currentUser: com.example.data.model.UserEntity? = null): List<MoreMenuItem> {
    val allMenuItems = listOf(
        MoreMenuItem("الطلبات أونلاين", "متابعة طلبات واتساب والتوصيل", Icons.Default.LocalShipping, Color(0xFF0288D1), AppScreen.Orders),
        MoreMenuItem("المخزون والتنبيهات", "الأصناف الناقصة وحركة المخزن", Icons.Default.Layers, Color(0xFFFFA000), AppScreen.Inventory),
        MoreMenuItem("المشتريات", "فواتير الشراء وتوريد البضاعة", Icons.Default.ShoppingBag, Color(0xFF00897B), AppScreen.Purchases),
        MoreMenuItem("الموردون", "حسابات ومستحقات الموردين", Icons.Default.Business, Color(0xFF6A1B9A), AppScreen.Suppliers),
        MoreMenuItem("المصروفات والإيرادات", "مصاريف المحل والدخل الإضافي", Icons.Default.ReceiptLong, Color(0xFFD32F2F), AppScreen.ExpensesIncome),
        MoreMenuItem("الخزائن والحسابات", "الخزينة، البنك، المحافظ", Icons.Default.AccountBalanceWallet, Color(0xFF2E7D32), AppScreen.Accounts),
        MoreMenuItem("التقارير والأرباح", "ملخص الأرباح والسيولة", Icons.Default.Analytics, Color(0xFF1565C0), AppScreen.Reports),
        MoreMenuItem("سجل الحركات", "سجل العمليات المالية والمصروفات", Icons.Default.History, Color(0xFF00838F), AppScreen.ActivityLog),
        MoreMenuItem("سجل المرتجعات", "المرتجعات والتعويضات", Icons.Default.AssignmentReturn, Color(0xFFE65100), AppScreen.Returns),
        MoreMenuItem("إعدادات المتجر", "بيانات المتجر، الأمان، المستخدمون، النسخ الاحتياطي والتصفير", Icons.Default.Settings, Color(0xFF5D4037), AppScreen.Settings),
        MoreMenuItem("حول التطبيق", "بيانات النظام والإصدار", Icons.Default.Info, Color(0xFF37474F), AppScreen.About)
    )
    return allMenuItems.filter { item ->
        if (currentUser == null) true else AppScreen.canAccess(currentUser, item.destination)
    }
}

@Composable
fun MoreScreen(
    currentUser: com.example.data.model.UserEntity? = null,
    onNavigate: (AppScreen) -> Unit
) {
    val menuItems = getMoreMenuItemsForUser(currentUser)

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp)
            .testTag("more_screen")
    ) {
        Text(
            text = "المزيد من الأقسام والإعدادات",
            style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold)
        )
        Text(
            text = "إدارة العمليات المحاسبية، التقارير الشاملة، والنسخ الاحتياطي",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        Spacer(modifier = Modifier.height(16.dp))

        LazyVerticalGrid(
            columns = GridCells.Adaptive(minSize = 160.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.fillMaxSize()
        ) {
            items(menuItems, key = { it.title }) { item ->
                MoreMenuCard(item = item, onClick = { onNavigate(item.destination) })
            }
        }
    }
}

@Composable
fun MoreMenuCard(
    item: MoreMenuItem,
    onClick: () -> Unit
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .height(118.dp)
            .clickable { onClick() }
            .testTag("more_card_${item.title}"),
        shape = RoundedCornerShape(16.dp),
        border = androidx.compose.foundation.BorderStroke(1.dp, item.color.copy(alpha = 0.15f)),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp)
    ) {
        Column(
            modifier = Modifier
                .padding(14.dp)
                .fillMaxSize(),
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .background(item.color.copy(alpha = 0.12f), RoundedCornerShape(12.dp)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(imageVector = item.icon, contentDescription = null, tint = item.color, modifier = Modifier.size(22.dp))
                }
                Icon(
                    imageVector = Icons.Default.ChevronLeft,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f),
                    modifier = Modifier.size(18.dp)
                )
            }

            Column {
                Text(
                    text = item.title,
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1
                )
                Text(
                    text = item.subtitle,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1
                )
            }
        }
    }
}
