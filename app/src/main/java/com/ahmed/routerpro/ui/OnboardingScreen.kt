package com.ahmed.routerpro.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Chat
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Router
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch

private val supportedRouterModels = listOf(
    "كشف تلقائي",
    "Huawei DN8245V",
    "Huawei DN8245X6",
    "Huawei DG8045",
    "ZTE H188A / H168N",
    "ZTE H108N",
    "TP-Link VN020-F3",
    "TP-Link TD-W9960",
    "TP-Link VR400 / VR600",
    "Zyxel VMG3625",
    "Totolink ND300",
    "Green Packet IL-410TD-A"
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun OnboardingScreen(
    initialModel: String,
    initialUser: String,
    initialPass: String,
    onWhatsAppSupport: () -> Unit,
    onFinish: (selectedModel: String, adminUser: String, adminPass: String) -> Unit
) {
    val pagerState = rememberPagerState(pageCount = { 3 })
    val scope = rememberCoroutineScope()

    var selectedModel by remember { mutableStateOf(initialModel.ifBlank { "كشف تلقائي" }) }
    var user by remember { mutableStateOf(initialUser) }
    var pass by remember { mutableStateOf(initialPass) }
    var showPass by remember { mutableStateOf(false) }

    AmbientGlassBackground(darkTheme = true) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .padding(horizontal = 20.dp, vertical = 14.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Surface(
                    onClick = onWhatsAppSupport,
                    shape = CircleShape,
                    color = AppColors.WhatsApp.copy(alpha = 0.16f),
                    border = androidx.compose.foundation.BorderStroke(1.dp, AppColors.WhatsApp.copy(alpha = 0.45f))
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(Icons.Rounded.Chat, null, tint = AppColors.WhatsApp, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("الدعم", color = AppColors.WhatsApp, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    }
                }
                TextButton(onClick = { onFinish(selectedModel, user, pass) }) {
                    Text("تخطي", color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }

            HorizontalPager(
                state = pagerState,
                modifier = Modifier.weight(1f).fillMaxWidth()
            ) { page ->
                when (page) {
                    0 -> WelcomeSlide()
                    1 -> ModelSelectionSlide(selectedModel) { selectedModel = it }
                    else -> CredentialsSlide(
                        user = user,
                        pass = pass,
                        showPass = showPass,
                        onUserChange = { user = it },
                        onPassChange = { pass = it },
                        onTogglePass = { showPass = !showPass }
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically
            ) {
                repeat(3) { idx ->
                    val active = pagerState.currentPage == idx
                    Box(
                        modifier = Modifier
                            .padding(horizontal = 4.dp)
                            .height(7.dp)
                            .width(if (active) 28.dp else 8.dp)
                            .clip(CircleShape)
                            .background(if (active) AppColors.Cyan else Color.White.copy(alpha = 0.22f))
                    )
                }
            }

            Button(
                onClick = {
                    if (pagerState.currentPage < 2) {
                        scope.launch { pagerState.animateScrollToPage(pagerState.currentPage + 1) }
                    } else {
                        onFinish(selectedModel, user, pass)
                    }
                },
                modifier = Modifier.fillMaxWidth().height(52.dp),
                shape = RoundedCornerShape(16.dp),
                contentPadding = PaddingValues(0.dp),
                colors = ButtonDefaults.buttonColors(containerColor = Color.Transparent)
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Brush.horizontalGradient(listOf(AppColors.Emerald, AppColors.Cyan))),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = if (pagerState.currentPage < 2) "التالي" else "ابدأ استخدام راوتر برو",
                        color = Color(0xFF041A1D),
                        fontSize = 16.sp,
                        fontWeight = FontWeight.ExtraBold
                    )
                }
            }

            Spacer(Modifier.height(10.dp))
            Text(
                text = "تصميم وإنشاء Ahmed",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.85f),
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}

@Composable
private fun WelcomeSlide() {
    Column(
        modifier = Modifier.fillMaxSize(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Box(
            modifier = Modifier
                .size(124.dp)
                .clip(RoundedCornerShape(34.dp))
                .background(
                    Brush.linearGradient(
                        listOf(AppColors.Emerald.copy(alpha = 0.24f), AppColors.Cyan.copy(alpha = 0.16f))
                    )
                )
                .border(
                    1.5.dp,
                    Brush.linearGradient(listOf(AppColors.Emerald, AppColors.Cyan)),
                    RoundedCornerShape(34.dp)
                ),
            contentAlignment = Alignment.Center
        ) {
            Icon(Icons.Rounded.Router, null, tint = AppColors.Cyan, modifier = Modifier.size(64.dp))
        }
        Spacer(Modifier.height(26.dp))
        Text(
            "مرحباً بك في راوتر برو",
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.ExtraBold,
            color = Color.White,
            textAlign = TextAlign.Center
        )
        Spacer(Modifier.height(10.dp))
        Text(
            "تحكّم كامل في الواي فاي والأجهزة المتصلة وسرعة الإنترنت وفحص الخط الأرضي بواجهة حديثة وسهلة.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center
        )
        Spacer(Modifier.height(24.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            FeatureChipCard("سريع وآمن", Icons.Rounded.Security, AppColors.Emerald, Modifier.weight(1f))
            FeatureChipCard("فحص ذكي", Icons.Rounded.Speed, AppColors.Cyan, Modifier.weight(1f))
            FeatureChipCard("كود QR", Icons.Rounded.Wifi, AppColors.Indigo, Modifier.weight(1f))
        }
    }
}

@Composable
private fun FeatureChipCard(title: String, icon: ImageVector, color: Color, modifier: Modifier) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.72f),
        border = androidx.compose.foundation.BorderStroke(1.dp, color.copy(alpha = 0.35f))
    ) {
        Column(
            modifier = Modifier.padding(vertical = 12.dp, horizontal = 6.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Icon(icon, null, tint = color, modifier = Modifier.size(22.dp))
            Spacer(Modifier.height(6.dp))
            Text(title, fontSize = 11.sp, fontWeight = FontWeight.Bold, color = Color.White)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ModelSelectionSlide(selectedModel: String, onSelect: (String) -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.Center
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Rounded.AutoAwesome, null, tint = AppColors.Cyan, modifier = Modifier.size(26.dp))
            Spacer(Modifier.width(8.dp))
            Text(
                "اختر موديل راوترك",
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.ExtraBold,
                color = Color.White
            )
        }
        Spacer(Modifier.height(6.dp))
        Text(
            "اختيار الموديل يساعد التطبيق يفتح إعداداتك مباشرة مثل التطبيقات الاحترافية — أو سيبها على «كشف تلقائي».",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.height(16.dp))
        GlassCard {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                supportedRouterModels.forEach { model ->
                    FilterChip(
                        selected = selectedModel == model,
                        onClick = { onSelect(model) },
                        label = { Text(model, fontSize = 12.sp) }
                    )
                }
            }
        }
    }
}

@Composable
private fun CredentialsSlide(
    user: String,
    pass: String,
    showPass: Boolean,
    onUserChange: (String) -> Unit,
    onPassChange: (String) -> Unit,
    onTogglePass: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.Center
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Rounded.Lock, null, tint = AppColors.Emerald, modifier = Modifier.size(26.dp))
            Spacer(Modifier.width(8.dp))
            Text(
                "بيانات دخول الراوتر (اختياري)",
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.ExtraBold,
                color = Color.White
            )
        }
        Spacer(Modifier.height(6.dp))
        Text(
            "دي بيانات صفحة إدارة الراوتر المكتوبة على ظهر الراوتر (مش باسورد الواي فاي). بتُحفظ مشفّرة محلياً على جهازك فقط.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.height(16.dp))
        GlassCard(glowColor = AppColors.Emerald) {
            OutlinedTextField(
                value = user,
                onValueChange = onUserChange,
                label = { Text("اسم المستخدم (عادة admin)") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(Modifier.height(10.dp))
            OutlinedTextField(
                value = pass,
                onValueChange = onPassChange,
                label = { Text("كلمة مرور صفحة الراوتر") },
                singleLine = true,
                visualTransformation = if (showPass) VisualTransformation.None else PasswordVisualTransformation(),
                trailingIcon = {
                    IconButton(onClick = onTogglePass) {
                        Icon(if (showPass) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility, null)
                    }
                },
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}
