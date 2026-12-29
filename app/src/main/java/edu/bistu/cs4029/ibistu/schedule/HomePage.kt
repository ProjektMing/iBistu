package edu.bistu.cs4029.ibistu.schedule

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenu
import androidx.compose.material3.ExposedDropdownMenuAnchorType
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import edu.bistu.cs4029.ibistu.common.state.AppState

/** 按周展示的七列课程表首页。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomePage(state: AppState, modifier: Modifier = Modifier) {
    // 判断是否已登录：有 Cookie 或 loginResult 成功
    val isLoggedIn = state.login.getAllCookies().isNotEmpty()
        || (state.loginResult?.isSuccess == true)

    // 未登录且无缓存课表数据时才提示登录；允许离线查看已缓存课表
    if (!isLoggedIn && state.courses.isEmpty()) {
        Box(modifier = modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text("请先在 Profile 中登录", style = MaterialTheme.typography.bodyLarge)
        }
        return
    }

    // 已登录但课表为空（如课表尚未发布）—— 仍渲染完整 UI，保留学期切换功能
    BoxWithConstraints(modifier.fillMaxSize().statusBarsPadding()) {
        ScheduleContent(state, wide = maxWidth >= 600.dp && maxWidth > maxHeight)
    }

    if (state.showEmptyClassroomSheet) {
        EmptyClassroomSheet(state)
    }
}

@Composable
private fun ScheduleContent(state: AppState, wide: Boolean) {
    val context = LocalContext.current
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 8.dp, vertical = 6.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(
                onClick = {
                    val data = ScheduleData(
                        termName = state.termName,
                        courses = state.courses,
                        termWeeks = state.termWeeks,
                        termCode = state.termCode
                    )
                    ScheduleToIcal.shareIcs(context, data)
                }
            ) {
                Icon(
                    imageVector = Icons.Filled.Share,
                    contentDescription = "导出课表"
                )
            }
            SemesterSelector(
                termOptions = state.termOptions,
                currentTermCode = state.termCode,
                currentTermName = state.termName,
                selectedTermName = state.selectedTermName,
                isLoading = state.isLoadingTerm,
                onSwitchToTerm = { code, name -> state.switchToTerm(code, name) },
                modifier = Modifier.weight(1f)
            )
            if (wide) WeekNavigator(state = state)
            TextButton(onClick = {
                state.showExamPage = true
            }) {
                Text("考试安排", style = MaterialTheme.typography.bodyMedium)
            }
        }
        if (state.termSwitchError.isNotBlank()) {
            Text(
                text = state.termSwitchError,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.fillMaxWidth(),
                textAlign = TextAlign.Center
            )
        }
        Spacer(Modifier.height(4.dp))
        if (!wide) WeekNavigator(Modifier.fillMaxWidth(), state)
        state.termWeeks[state.currentWeek]?.let { week ->
            // FIXME: 切周/切学期后教学周日期可能因缓存/时区偏移不正确
            if (week.startDate.isNotBlank() || week.endDate.isNotBlank()) {
                Text(
                    text = formatDateRange(week.startDate, week.endDate),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.fillMaxWidth(),
                    textAlign = TextAlign.Center
                )
            }
        }
        Spacer(Modifier.height(4.dp))
        WeeklyTimeTable(
            courses = state.courses,
            currentWeek = state.currentWeek,
            inkMode = state.inkMode,
            onLongPressCell = { dayOfWeek, section ->
                state.queryEmptyClassroomsAt(dayOfWeek, section)
            }
        )
    }
}

/** 学期名称下拉选择框。列表为空时仅显示纯文本，有列表时显示可交互下拉框。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SemesterSelector(
    termOptions: List<TermOption>,
    currentTermCode: String,
    currentTermName: String,
    selectedTermName: String,
    isLoading: Boolean,
    onSwitchToTerm: (String, String) -> Unit,
    modifier: Modifier = Modifier
) {
    val displayText = selectedTermName.ifBlank {
        termOptions.firstOrNull { it.termCode == currentTermCode }?.termName ?: currentTermName
    }

    if (termOptions.isEmpty()) {
        // 学期列表尚未加载：显示纯文本，与改造前行为一致
        Text(
            text = if (isLoading) "加载中…" else displayText,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
            textAlign = TextAlign.Center,
            modifier = modifier
        )
        return
    }

    // 学期列表已加载：显示可交互下拉框
    var expanded by remember { mutableStateOf(false) }
    ExposedDropdownMenuBox(
        expanded = expanded,
        onExpandedChange = { if (!isLoading) expanded = it },
        modifier = modifier
    ) {
        OutlinedTextField(
            value = if (isLoading) "加载中…" else displayText,
            onValueChange = {},
            readOnly = true,
            singleLine = true,
            textStyle = MaterialTheme.typography.titleMedium.copy(
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center
            ),
            trailingIcon = {
                if (isLoading) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(20.dp).padding(end = 4.dp),
                        strokeWidth = 2.dp
                    )
                } else {
                    ExposedDropdownMenuDefaults.TrailingIcon(expanded = expanded)
                }
            },
            modifier = Modifier
                .menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable, enabled = !isLoading)
                .fillMaxWidth(),
            colors = ExposedDropdownMenuDefaults.outlinedTextFieldColors()
        )
        ExposedDropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false }
        ) {
            termOptions.forEach { option ->
                val isSelected = option.termCode == currentTermCode
                DropdownMenuItem(
                    text = {
                        Text(
                            text = option.termName,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal
                        )
                    },
                    onClick = {
                        if (!isSelected) {
                            onSwitchToTerm(option.termCode, option.termName)
                        }
                        expanded = false
                    }
                )
            }
        }
    }
}

private fun formatDateRange(start: String, end: String): String {
    fun format(value: String): String {
        val parts = value.substringBefore(' ').split('-')
        if (parts.size < 3) return value
        val month = parts[1].trimStart('0').ifBlank { "0" }
        val day = parts[2].trimStart('0').ifBlank { "0" }
        return "${month}月${day}日"
    }

    return listOf(start, end)
        .filter(String::isNotBlank)
        .joinToString(" — ", transform = ::format)
}

@Composable
private fun WeekNavigator(modifier: Modifier = Modifier, state: AppState) {
    val currentWeek = state.currentWeek
    val weekRange = state.weekRange
    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically
    ) {
        IconButton(onClick = { state.currentWeek-- }, enabled = currentWeek > weekRange.first) {
            Text("<", style = MaterialTheme.typography.titleLarge)
        }
        Text(
            text = "第 $currentWeek 周",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(horizontal = 16.dp)
        )
        IconButton(onClick = { state.currentWeek++ }, enabled = currentWeek < weekRange.last) {
            Text(">", style = MaterialTheme.typography.titleLarge)
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun WeeklyTimeTable(
    courses: List<Course>,
    currentWeek: Int,
    inkMode: Boolean,
    onLongPressCell: (dayOfWeek: Int, section: Int) -> Unit
) {
    val rowHeight = 52.dp
    val sectionLabelWidth = 38.dp
    val weekCourses = remember(courses, currentWeek) {
        courses.filter { ScheduleUtils.isCourseInWeek(it.week, currentWeek) }
    }

    var selectedCell by rememberSaveable(currentWeek, courses) { mutableStateOf<Pair<Int, Int>?>(null) }
    selectedCell?.let { (day, section) ->
        val matches = weekCourses.filter { it.covers(day, section) }
        if (matches.isNotEmpty()) CourseOverview(courses = matches, onDismiss = { selectedCell = null })
    }

    Column {
        WeekdayHeader(sectionLabelWidth)
        HorizontalDivider(thickness = 1.dp, color = MaterialTheme.colorScheme.outlineVariant)

        BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
            val dayWidth = (maxWidth - sectionLabelWidth) / DAYS_PER_WEEK

            // 课程卡片（下层，穿透触摸）
            weekCourses.forEach { course ->
                val topOffset = (rowHeight + DIVIDER_SIZE) * (course.beginSection - 1).toFloat()
                val sectionSpan = course.endSection - course.beginSection + 1
                val cardHeight = (rowHeight + DIVIDER_SIZE) * sectionSpan.toFloat() - 2.dp
                val leftOffset = sectionLabelWidth + dayWidth * (course.dayOfWeek - 1).toFloat()

                Box(
                    modifier = Modifier
                        .offset(x = leftOffset + CELL_PADDING, y = topOffset + CELL_PADDING)
                        .width(dayWidth - CELL_PADDING * 2)
                        .height(cardHeight)
                ) {
                    TimeTableCell(course = course, inkMode = inkMode)
                }
            }

            // 上层网格统一响应点击与长按，跨节课程每一格都可操作。
            TimetableGrid(
                rowHeight = rowHeight,
                sectionLabelWidth = sectionLabelWidth,
                courses = weekCourses,
                onSelect = { day, section -> selectedCell = day to section },
                onLongPressCell = onLongPressCell
            )

            if (weekCourses.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(120.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = if (courses.isEmpty()) "课表尚未发布" else "本周无课",
                        style = MaterialTheme.typography.bodyMedium
                    )
                }
            }
        }
    }
}

@Composable
private fun WeekdayHeader(sectionLabelWidth: androidx.compose.ui.unit.Dp) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.3f))
            .padding(vertical = 6.dp)
    ) {
        Spacer(Modifier.width(sectionLabelWidth))
        for (day in 1..DAYS_PER_WEEK) {
            Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                Text(
                    text = ScheduleUtils.dayLabels[day] ?: "?",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary
                )
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun TimetableGrid(
    rowHeight: androidx.compose.ui.unit.Dp,
    sectionLabelWidth: androidx.compose.ui.unit.Dp,
    courses: List<Course>,
    onSelect: (Int, Int) -> Unit,
    onLongPressCell: (dayOfWeek: Int, section: Int) -> Unit
) {
    Column(Modifier.fillMaxWidth()) {
        for (section in 1..SECTION_COUNT) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(rowHeight)
            ) {
                SectionLabel(section = section, width = sectionLabelWidth)
                repeat(DAYS_PER_WEEK) { dayIndex ->
                    val dayOfWeek = dayIndex + 1
                    val hasCourse = courses.any { it.covers(dayOfWeek, section) }
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .testTag("cell-$dayOfWeek-$section")
                            .combinedClickable(
                                onClickLabel = if (hasCourse) "课程全览" else null,
                                onClick = { if (hasCourse) onSelect(dayOfWeek, section) },
                                onLongClickLabel = "查询空教室",
                                onLongClick = { onLongPressCell(dayOfWeek, section) }
                            )
                    ) {
                        if (dayIndex < DAYS_PER_WEEK - 1) {
                            Box(
                                modifier = Modifier
                                    .align(Alignment.CenterEnd)
                                    .width(DIVIDER_SIZE)
                                    .fillMaxHeight()
                                    .background(MaterialTheme.colorScheme.outlineVariant)
                            )
                        }
                    }
                }
            }
            if (section < SECTION_COUNT) {
                HorizontalDivider(thickness = DIVIDER_SIZE, color = MaterialTheme.colorScheme.outlineVariant)
            }
        }
    }
}

@Composable
private fun SectionLabel(section: Int, width: androidx.compose.ui.unit.Dp) {
    val startTime = sectionStartTimes.getOrNull(section - 1)
    Box(
        modifier = Modifier
            .width(width)
            .fillMaxHeight(),
        contentAlignment = Alignment.TopCenter
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                text = section.toString(),
                fontSize = 11.sp,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            startTime?.let {
                Text(
                    text = it,
                    fontSize = 7.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun TimeTableCell(modifier: Modifier = Modifier, course: Course, inkMode: Boolean) {
    val (background, foreground) = MaterialTheme.colorScheme.courseColors(course.name.hashCode(), inkMode)
    Card(
        modifier = modifier.fillMaxSize(),
        shape = RoundedCornerShape(4.dp),
        colors = CardDefaults.cardColors(containerColor = background, contentColor = foreground),
        border = if (inkMode) BorderStroke(1.dp, foreground) else null
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 2.dp, vertical = 3.dp)
        ) {
            Text(
                text = course.name,
                fontSize = 10.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                lineHeight = 11.sp
            )
            Spacer(Modifier.height(1.dp))
            Text(
                text = "${course.beginTime.take(5)}-${course.endTime.take(5)}",
                fontSize = 8.sp,
                color = foreground
            )
            if (course.classroom.isNotBlank()) {
                Text(
                    text = course.classroom,
                    fontSize = 8.sp,
                    color = foreground,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

/** 使用同一组 Material 主题容器色和文本色，动态配色和暗色主题均可跟随切换。 */
internal fun ColorScheme.courseColors(hash: Int, inkMode: Boolean): Pair<Color, Color> {
    if (inkMode) return surface to onSurface
    return when ((hash and Int.MAX_VALUE) % 3) {
        0 -> primaryContainer to onPrimaryContainer
        1 -> secondaryContainer to onSecondaryContainer
        else -> tertiaryContainer to onTertiaryContainer
    }
}

private fun Course.covers(day: Int, section: Int) =
    dayOfWeek == day && section in beginSection..endSection

@Composable
private fun CourseOverview(courses: List<Course>, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("课程全览") },
        confirmButton = { TextButton(onClick = onDismiss) { Text("关闭") } },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                courses.forEachIndexed { index, course ->
                    if (index > 0) HorizontalDivider()
                    Text(course.name, style = MaterialTheme.typography.titleLarge)
                    val day = ScheduleUtils.dayLabels[course.dayOfWeek]
                    val sections = if (course.beginSection == course.endSection) {
                        course.beginSection.toString()
                    } else {
                        "${course.beginSection}–${course.endSection}"
                    }
                    Text("周$day · 第${sections}节  ${course.beginTime}–${course.endTime}")
                    Text("周次  ${course.week}")
                    if (course.teacher.isNotBlank()) Text("教师  ${course.teacher}")
                    if (course.campus.isNotBlank()) Text("校区  ${course.campus}")
                    if (course.classroom.isNotBlank()) Text("教室  ${course.classroom}")
                    if (course.code.isNotBlank()) Text("课程号  ${course.code}")
                    if (course.credit.isNotBlank()) Text("学分  ${course.credit}")
                }
            }
        }
    )
}

// ── 空教室查询 BottomSheet ────────────────────────────────

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun EmptyClassroomSheet(state: AppState) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    ModalBottomSheet(
        onDismissRequest = {
            state.showEmptyClassroomSheet = false
        },
        sheetState = sheetState
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .padding(bottom = 32.dp)
        ) {
            Text(
                text = "查询空教室",
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold
            )
            if (state.queryContextText.isNotBlank()) {
                Spacer(Modifier.height(4.dp))
                Text(
                    text = state.queryContextText,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Spacer(Modifier.height(12.dp))

            if (state.isClassTimeQuery) {
                Text(
                    text = "📚 要好好上课哦",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary,
                    fontWeight = FontWeight.Medium
                )
                Spacer(Modifier.height(8.dp))
            }

            when {
                state.isLoadingEmptyClassrooms -> {
                    Box(
                        modifier = Modifier.fillMaxWidth().height(120.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            CircularProgressIndicator()
                            Spacer(Modifier.height(8.dp))
                            Text("正在查询空闲教室…", style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                }

                state.emptyClassroomError.isNotBlank() && state.emptyClassrooms.isEmpty() -> {
                    Box(
                        modifier = Modifier.fillMaxWidth().height(80.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = state.emptyClassroomError,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.error
                        )
                    }
                }

                else -> {
                    var searchText by remember { mutableStateOf("") }
                    val filtered = remember(state.emptyClassrooms, searchText) {
                        if (searchText.isBlank()) state.emptyClassrooms
                        else state.emptyClassrooms.filter {
                            it.name.contains(searchText, ignoreCase = true)
                        }
                    }

                    OutlinedTextField(
                        value = searchText,
                        onValueChange = { searchText = it },
                        placeholder = { Text("搜索教室名称…") },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("emptyClassroomSearch")
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = "共 ${filtered.size} 间空闲教室" +
                            if (searchText.isNotBlank()) "（共 ${state.emptyClassrooms.size} 间）" else "",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.height(4.dp))
                    if (filtered.isEmpty()) {
                        Box(
                            modifier = Modifier.fillMaxWidth().height(60.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text("无匹配结果", style = MaterialTheme.typography.bodyMedium)
                        }
                    } else {
                        LazyColumn(modifier = Modifier.height(400.dp)) {
                            items(filtered, key = { it.id }) { room ->
                                EmptyClassroomRow(room)
                                HorizontalDivider(
                                    thickness = 0.5.dp,
                                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun EmptyClassroomRow(room: EmptyClassroom) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 8.dp, horizontal = 4.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = room.name,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.SemiBold
            )
            Text(
                text = "${room.classSeats}座",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.primary
            )
        }
        Spacer(Modifier.height(2.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                text = room.buildingName,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                text = "${room.floor}层",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                text = room.typeName,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        if (room.note.isNotBlank()) {
            Text(
                text = room.note,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f)
            )
        }
    }
}

private const val DAYS_PER_WEEK = 7
private const val SECTION_COUNT = 12
private val DIVIDER_SIZE = 0.5.dp
private val CELL_PADDING = 1.5.dp

private val sectionStartTimes = listOf(
    "08:00", "08:50", "09:50", "10:40", "11:30", "13:30", "14:20",
    "15:20", "16:10", "18:30", "19:20", "20:10"
)
