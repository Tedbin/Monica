package takagi.ru.monica.ui.main.layout

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import takagi.ru.monica.ui.glass.GlassTints
import takagi.ru.monica.ui.glass.liquidGlassSurface
import takagi.ru.monica.ui.glass.prismalGlassLayer
import takagi.ru.monica.ui.glass.rememberPrismalGlassLayer
import takagi.ru.monica.ui.main.navigation.BottomNavItem
import takagi.ru.monica.ui.main.navigation.DockLabel
import takagi.ru.monica.ui.main.navigation.shortLabelRes
import takagi.ru.monica.ui.theme.LocalPowerSavePolicy

@Composable
fun AdaptiveMainScaffold(
    isCompactWidth: Boolean,
    tabs: List<BottomNavItem>,
    currentTab: BottomNavItem,
    onTabSelected: (BottomNavItem) -> Unit,
    content: @Composable (PaddingValues) -> Unit
) {
    val glassBackdrop = rememberPrismalGlassLayer()

    Scaffold(
            bottomBar = {
                if (isCompactWidth) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .navigationBarsPadding()
                            .padding(start = 20.dp, end = 20.dp, bottom = 12.dp, top = 4.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        val isPowerSave = LocalPowerSavePolicy.current.isPowerSaveMode
                        val glass = GlassTints.chrome()
                        val pillShape = CircleShape

                        NavigationBar(
                            modifier = Modifier
                                .fillMaxWidth()
                                .then(
                                    if (isPowerSave) {
                                        Modifier
                                            .clip(pillShape)
                                            .background(MaterialTheme.colorScheme.surfaceContainerHigh, pillShape)
                                            .border(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f), pillShape)
                                    } else {
                                        Modifier.liquidGlassSurface(
                                            shape = pillShape,
                                            tint = glass,
                                            animateSheen = true,
                                            backdrop = glassBackdrop
                                        )
                                    }
                                ),
                            tonalElevation = 0.dp,
                            containerColor = Color.Transparent,
                            windowInsets = WindowInsets(0, 0, 0, 0)
                        ) {
                            tabs.forEach { item ->
                                val label = stringResource(item.shortLabelRes())
                                NavigationBarItem(
                                    selected = item.key == currentTab.key,
                                    onClick = { onTabSelected(item) },
                                    colors = NavigationBarItemDefaults.colors(
                                        selectedIconColor = MaterialTheme.colorScheme.primary,
                                        selectedTextColor = MaterialTheme.colorScheme.primary,
                                        indicatorColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.14f),
                                        unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                        unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant
                                    ),
                                    icon = { Icon(item.icon, contentDescription = label) },
                                    label = {
                                        DockLabel(label)
                                    }
                                )
                            }
                        }
                    }
                }
            },
            floatingActionButton = {}
        ) { paddingValues ->
            if (isCompactWidth) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .prismalGlassLayer(glassBackdrop)
                ) {
                    content(paddingValues)
                }
            } else {
                Row(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(paddingValues)
                ) {
                    NavigationRail(
                        containerColor = MaterialTheme.colorScheme.surface
                    ) {
                        Column(
                            modifier = Modifier
                                .verticalScroll(rememberScrollState())
                                .padding(vertical = 8.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            tabs.forEach { item ->
                                val label = stringResource(item.shortLabelRes())
                                NavigationRailItem(
                                    selected = item.key == currentTab.key,
                                    onClick = { onTabSelected(item) },
                                    icon = { Icon(item.icon, contentDescription = label) },
                                    label = {
                                        Text(
                                            text = label,
                                            maxLines = 2,
                                            overflow = TextOverflow.Clip
                                        )
                                    },
                                    alwaysShowLabel = true
                                )
                            }
                        }
                    }

                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .prismalGlassLayer(glassBackdrop)
                    ) {
                        content(PaddingValues())
                    }
                }
            }
        }
}
