package com.gemini.hw.nativeapp.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CloseFullscreen
import androidx.compose.material.icons.filled.OpenInFull
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.json.JSONArray
import org.json.JSONObject

/**
 * Native Compose renderer for Gemini's `<TemplateWidget ...>{json}</TemplateWidget>` blocks.
 * Renders `comparison_table` with horizontal tabs, colored badges, and clean 2-column key-value rows
 * matching Brave/Chrome's mobile Gemini layout, plus a graceful fallback for other widget recipes.
 */
@Composable
fun TemplateWidgetCard(
    block: MarkdownBlock.TemplateWidget,
    primaryColor: Color,
    codeBgColor: Color,
    textColor: Color
) {
    val parsedRoot = remember(block.jsonPayload) {
        try {
            JSONObject(block.jsonPayload)
        } catch (_: Exception) {
            null
        }
    }

    val cardBg = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.42f)
    val innerBg = MaterialTheme.colorScheme.surface.copy(alpha = 0.72f)
    val borderColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f)

    if (parsedRoot == null) {
        // Never dump unreadable broken JSON; show clean header if available
        if (!block.headerTitle.isNullOrBlank()) {
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = cardBg,
                modifier = Modifier
                    .fillMaxWidth()
                    .border(1.dp, borderColor, RoundedCornerShape(14.dp))
            ) {
                Text(
                    text = block.headerTitle,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 15.sp,
                    color = textColor,
                    modifier = Modifier.padding(14.dp)
                )
            }
        }
        return
    }

    val children = parsedRoot.optJSONArray("children") ?: JSONArray()
    var title: String? = block.headerTitle
    var eyebrow: String? = null
    val tabCards = mutableListOf<WidgetItemCard>()
    val sharedTableRows = mutableListOf<List<String>>()
    val looseRows = mutableListOf<Pair<String, String>>()
    val looseTexts = mutableListOf<String>()

    for (i in 0 until children.length()) {
        val child = children.optJSONObject(i) ?: continue
        when (child.optString("type")) {
            "heading" -> {
                if (title.isNullOrBlank()) title = child.optString("title").takeIf { it.isNotBlank() }
                if (eyebrow.isNullOrBlank()) eyebrow = child.optString("eyebrow").takeIf { it.isNotBlank() }
            }
            "grid", "row", "columns", "tabs" -> {
                val gChildren = child.optJSONArray("children") ?: JSONArray()
                for (j in 0 until gChildren.length()) {
                    val box = gChildren.optJSONObject(j) ?: continue
                    val card = extractWidgetCard(box)
                    if (card != null) tabCards.add(card)
                }
            }
            "box", "card" -> {
                val card = extractWidgetCard(child)
                if (card != null) tabCards.add(card)
            }
            "table" -> {
                val matrix = extractMultiColumnTable(child)
                if (matrix.isNotEmpty() && matrix.any { it.size >= 3 }) {
                    sharedTableRows.addAll(matrix)
                } else {
                    extractTableRows(child, looseRows)
                }
            }
            "text", "body", "paragraph" -> {
                val t = child.optString("text", child.optString("content", ""))
                if (t.isNotBlank()) looseTexts.add(t)
            }
        }
    }

    // Distribute shared multi-column comparison table rows across their matching tab cards
    if (tabCards.isNotEmpty() && sharedTableRows.isNotEmpty()) {
        for (cIdx in tabCards.indices) {
            val card = tabCards[cIdx]
            if (card.rows.isEmpty()) {
                val mapped = sharedTableRows.mapNotNull { cols ->
                    val criterion = cols.getOrNull(0)?.trim().orEmpty()
                    val value = cols.getOrNull(cIdx + 1)?.trim().orEmpty()
                    if (criterion.isNotBlank() || value.isNotBlank()) {
                        criterion to value.ifBlank { "—" }
                    } else null
                }
                tabCards[cIdx] = card.copy(rows = mapped)
            }
        }
    } else if (sharedTableRows.isNotEmpty()) {
        sharedTableRows.forEach { cols ->
            if (cols.size >= 2) looseRows.add(cols[0] to cols[1])
        }
    }

    var selectedTab by remember(block.jsonPayload) { mutableIntStateOf(0) }
    var isExpandedMatrix by remember(block.jsonPayload) { mutableStateOf(false) }
    val tabListState = rememberLazyListState()

    LaunchedEffect(selectedTab) {
        if (tabCards.isNotEmpty() && selectedTab in tabCards.indices) {
            tabListState.animateScrollToItem(selectedTab)
        }
    }

    Surface(
        shape = RoundedCornerShape(16.dp),
        color = cardBg,
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, borderColor, RoundedCornerShape(16.dp))
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            if (!title.isNullOrBlank()) {
                Text(
                    text = title,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 16.sp,
                    lineHeight = 22.sp,
                    color = textColor
                )
            }
            if (!eyebrow.isNullOrBlank()) {
                Text(
                    text = eyebrow,
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 2.dp)
                )
            }

            if (tabCards.isNotEmpty()) {
                Spacer(modifier = Modifier.height(12.dp))
                if (!isExpandedMatrix) {
                    // Tab bar with auto-scroll + pinned expand button (matching Brave's comparison_table)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        LazyRow(
                            state = tabListState,
                            modifier = Modifier.weight(1f),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            itemsIndexed(tabCards) { idx, card ->
                                val active = idx == selectedTab
                                val tabBg = if (active) Color(0xFF1F3B73) else innerBg
                                val tabBorder = if (active) Color(0xFF4C8DF6) else borderColor
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(20.dp))
                                        .background(tabBg)
                                        .border(1.dp, tabBorder, RoundedCornerShape(20.dp))
                                        .clickable { selectedTab = idx }
                                        .padding(horizontal = 12.dp, vertical = 7.dp)
                                ) {
                                    if (active) {
                                        Box(
                                            modifier = Modifier
                                                .size(6.dp)
                                                .clip(CircleShape)
                                                .background(badgeDotColor(card.badgeTone))
                                        )
                                        Spacer(modifier = Modifier.width(6.dp))
                                    }
                                    Text(
                                        text = card.title.ifBlank { "Вариант ${idx + 1}" },
                                        fontSize = 13.sp,
                                        fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                                        color = if (active) Color(0xFFD2E3FC) else textColor,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }
                        Spacer(modifier = Modifier.width(4.dp))
                        IconButton(
                            onClick = { isExpandedMatrix = true },
                            modifier = Modifier.size(34.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.OpenInFull,
                                contentDescription = "Развернуть сравнение",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(10.dp))
                    val activeCard = tabCards.getOrElse(selectedTab) { tabCards.first() }
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = innerBg,
                        modifier = Modifier
                            .fillMaxWidth()
                            .border(1.dp, borderColor.copy(alpha = 0.6f), RoundedCornerShape(14.dp))
                    ) {
                        Column(modifier = Modifier.padding(14.dp)) {
                            if (activeCard.title.isNotBlank()) {
                                Text(
                                    text = activeCard.title,
                                    fontWeight = FontWeight.SemiBold,
                                    fontSize = 15.sp,
                                    color = textColor
                                )
                            }
                            if (!activeCard.badgeLabel.isNullOrBlank()) {
                                Spacer(modifier = Modifier.height(6.dp))
                                val (bgCol, fgCol) = badgeColors(activeCard.badgeTone)
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(12.dp))
                                        .background(bgCol)
                                        .padding(horizontal = 10.dp, vertical = 4.dp)
                                ) {
                                    Text(
                                        text = activeCard.badgeLabel,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Medium,
                                        color = fgCol
                                    )
                                }
                            }
                            if (activeCard.rows.isNotEmpty()) {
                                Spacer(modifier = Modifier.height(10.dp))
                                WidgetKvRows(
                                    rows = activeCard.rows,
                                    primaryColor = primaryColor,
                                    codeBgColor = codeBgColor,
                                    textColor = textColor,
                                    dividerColor = borderColor.copy(alpha = 0.5f)
                                )
                            }
                            activeCard.paragraphs.forEach { p ->
                                Spacer(modifier = Modifier.height(6.dp))
                                Text(
                                    text = parseInlineMarkdown(p, primaryColor, codeBgColor, textColor),
                                    fontSize = 13.sp,
                                    lineHeight = 19.sp,
                                    color = textColor
                                )
                            }
                        }
                    }
                } else {
                    // Expanded side-by-side matrix with fixed "Критерий" column (matching Brave's expanded view)
                    val allKeys = remember(tabCards) {
                        val keys = linkedSetOf<String>()
                        tabCards.forEach { c -> c.rows.forEach { (k, _) -> if (k.isNotBlank()) keys.add(k) } }
                        keys.toList()
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End
                    ) {
                        IconButton(
                            onClick = { isExpandedMatrix = false },
                            modifier = Modifier
                                .size(34.dp)
                                .clip(CircleShape)
                                .background(innerBg)
                        ) {
                            Icon(
                                imageVector = Icons.Default.CloseFullscreen,
                                contentDescription = "Свернуть сравнение",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(6.dp))
                    Row(modifier = Modifier.fillMaxWidth()) {
                        // Sticky left criteria column
                        Column(modifier = Modifier.width(110.dp)) {
                            Box(
                                modifier = Modifier
                                    .height(60.dp)
                                    .fillMaxWidth()
                                    .padding(end = 8.dp),
                                contentAlignment = Alignment.BottomStart
                            ) {
                                Text(
                                    text = "Критерий",
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            HorizontalDivider(color = borderColor, thickness = 1.dp)
                            allKeys.forEach { key ->
                                Box(
                                    modifier = Modifier
                                        .heightIn(min = 48.dp)
                                        .fillMaxWidth()
                                        .padding(vertical = 8.dp, horizontal = 4.dp),
                                    contentAlignment = Alignment.CenterStart
                                ) {
                                    Text(
                                        text = key,
                                        fontSize = 12.sp,
                                        lineHeight = 16.sp,
                                        fontWeight = FontWeight.Medium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                HorizontalDivider(color = borderColor.copy(alpha = 0.45f), thickness = 0.5.dp)
                            }
                        }

                        // Horizontally scrollable item columns
                        Row(
                            modifier = Modifier
                                .weight(1f)
                                .horizontalScroll(rememberScrollState())
                        ) {
                            tabCards.forEach { card ->
                                val rowMap = remember(card) { card.rows.toMap() }
                                Column(modifier = Modifier.width(150.dp)) {
                                    Column(
                                        modifier = Modifier
                                            .height(60.dp)
                                            .fillMaxWidth()
                                            .padding(horizontal = 8.dp),
                                        verticalArrangement = Arrangement.Bottom
                                    ) {
                                        Text(
                                            text = card.title,
                                            fontSize = 13.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            color = textColor,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        if (!card.badgeLabel.isNullOrBlank()) {
                                            val (_, fgCol) = badgeColors(card.badgeTone)
                                            Text(
                                                text = card.badgeLabel,
                                                fontSize = 11.sp,
                                                color = fgCol,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                    }
                                    HorizontalDivider(color = borderColor, thickness = 1.dp)
                                    allKeys.forEach { key ->
                                        Box(
                                            modifier = Modifier
                                                .heightIn(min = 48.dp)
                                                .fillMaxWidth()
                                                .padding(vertical = 8.dp, horizontal = 8.dp),
                                            contentAlignment = Alignment.CenterStart
                                        ) {
                                            Text(
                                                text = parseInlineMarkdown(rowMap[key] ?: "—", primaryColor, codeBgColor, textColor),
                                                fontSize = 12.5.sp,
                                                lineHeight = 16.sp,
                                                color = textColor
                                            )
                                        }
                                        HorizontalDivider(color = borderColor.copy(alpha = 0.45f), thickness = 0.5.dp)
                                    }
                                }
                            }
                        }
                    }
                }
            }

            if (looseRows.isNotEmpty()) {
                Spacer(modifier = Modifier.height(10.dp))
                WidgetKvRows(
                    rows = looseRows,
                    primaryColor = primaryColor,
                    codeBgColor = codeBgColor,
                    textColor = textColor,
                    dividerColor = borderColor.copy(alpha = 0.5f)
                )
            }

            looseTexts.forEach { p ->
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = parseInlineMarkdown(p, primaryColor, codeBgColor, textColor),
                    fontSize = 13.sp,
                    lineHeight = 19.sp,
                    color = textColor
                )
            }
        }
    }
}

@Composable
private fun WidgetKvRows(
    rows: List<Pair<String, String>>,
    primaryColor: Color,
    codeBgColor: Color,
    textColor: Color,
    dividerColor: Color
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        rows.forEachIndexed { idx, (k, v) ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 8.dp),
                verticalAlignment = Alignment.Top
            ) {
                Text(
                    text = k,
                    fontSize = 12.5.sp,
                    lineHeight = 17.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier
                        .weight(0.42f)
                        .padding(end = 10.dp)
                )
                Text(
                    text = parseInlineMarkdown(v, primaryColor, codeBgColor, textColor),
                    fontSize = 13.sp,
                    lineHeight = 18.sp,
                    color = textColor,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier.weight(0.58f)
                )
            }
            if (idx < rows.lastIndex) {
                HorizontalDivider(color = dividerColor, thickness = 0.5.dp)
            }
        }
    }
}

private data class WidgetItemCard(
    val title: String,
    val badgeLabel: String? = null,
    val badgeTone: String? = null,
    val rows: List<Pair<String, String>> = emptyList(),
    val paragraphs: List<String> = emptyList()
)

private fun extractWidgetCard(obj: JSONObject): WidgetItemCard? {
    val children = obj.optJSONArray("children")
    if (children == null || children.length() == 0) {
        val t = obj.optString("title", "")
        return if (t.isNotBlank()) WidgetItemCard(title = t) else null
    }
    var title = obj.optString("title", "")
    var badgeLabel: String? = null
    var badgeTone: String? = null
    val rows = mutableListOf<Pair<String, String>>()
    val paragraphs = mutableListOf<String>()

    fun walk(arr: JSONArray) {
        for (i in 0 until arr.length()) {
            val c = arr.optJSONObject(i) ?: continue
            when (c.optString("type")) {
                "heading" -> if (title.isBlank()) title = c.optString("title", "")
                "badge" -> if (badgeLabel == null) {
                    badgeLabel = c.optString("label", "").takeIf { it.isNotBlank() }
                    badgeTone = c.optString("tone", "")
                }
                "table" -> extractTableRows(c, rows)
                "kv", "stat", "attribute", "property" -> {
                    val k = c.optString("label", c.optString("key", c.optString("name", "")))
                    val v = c.optString("value", c.optString("text", ""))
                    if (k.isNotBlank() || v.isNotBlank()) rows.add(k to v)
                }
                "list" -> {
                    val items = c.optJSONArray("items") ?: c.optJSONArray("children") ?: JSONArray()
                    for (j in 0 until items.length()) {
                        val it = items.opt(j)
                        if (it is JSONObject) {
                            val k = it.optString("label", it.optString("key", ""))
                            val v = it.optString("value", it.optString("text", ""))
                            if (k.isNotBlank() && v.isNotBlank()) rows.add(k to v)
                            else if (v.isNotBlank()) paragraphs.add("• $v")
                        } else if (it is String && it.isNotBlank()) {
                            paragraphs.add("• $it")
                        }
                    }
                }
                "text", "body", "paragraph" -> {
                    val txt = c.optString("text", c.optString("content", ""))
                    if (txt.isNotBlank()) paragraphs.add(txt)
                }
                else -> {
                    val nested = c.optJSONArray("children")
                    if (nested != null) walk(nested)
                    else {
                        val k = c.optString("label", c.optString("key", ""))
                        val v = c.optString("value", "")
                        if (k.isNotBlank() && v.isNotBlank()) rows.add(k to v)
                    }
                }
            }
        }
    }

    walk(children)
    if (title.isBlank() && badgeLabel == null && rows.isEmpty() && paragraphs.isEmpty()) return null
    return WidgetItemCard(title, badgeLabel, badgeTone, rows, paragraphs)
}

private fun unwrapCellText(raw: Any?): String {
    return when (raw) {
        null, JSONObject.NULL -> ""
        is JSONObject -> raw.optString("text")
            .ifBlank { raw.optString("label") }
            .ifBlank { raw.optString("value") }
            .ifBlank { raw.optString("title") }
        is JSONArray -> buildList {
            for (i in 0 until raw.length()) {
                val s = unwrapCellText(raw.opt(i)).trim()
                if (s.isNotEmpty()) add(s)
            }
        }.joinToString(", ")
        else -> raw.toString()
    }
}

private fun extractMultiColumnTable(tableObj: JSONObject): List<List<String>> {
    val rows = tableObj.optJSONArray("rows") ?: return emptyList()
    val result = mutableListOf<List<String>>()
    for (i in 0 until rows.length()) {
        val row = rows.opt(i)
        if (row is JSONArray) {
            result.add((0 until row.length()).map { unwrapCellText(row.opt(it)) })
        } else if (row is JSONObject) {
            val cells = row.optJSONArray("cells")
            if (cells != null) {
                result.add((0 until cells.length()).map { unwrapCellText(cells.opt(it)) })
            }
        }
    }
    return result
}

private fun extractTableRows(tableObj: JSONObject, out: MutableList<Pair<String, String>>) {
    val rows = tableObj.optJSONArray("rows") ?: return
    for (i in 0 until rows.length()) {
        val row = rows.opt(i)
        if (row is JSONArray && row.length() >= 2) {
            out.add(unwrapCellText(row.opt(0)) to unwrapCellText(row.opt(1)))
        } else if (row is JSONObject) {
            val cells = row.optJSONArray("cells")
            if (cells != null && cells.length() >= 2) {
                out.add(unwrapCellText(cells.opt(0)) to unwrapCellText(cells.opt(1)))
            } else {
                val k = unwrapCellText(row.opt("label")).ifBlank { unwrapCellText(row.opt("key")) }
                val v = unwrapCellText(row.opt("value"))
                if (k.isNotBlank() || v.isNotBlank()) out.add(k to v)
            }
        }
    }
}

private fun badgeDotColor(tone: String?): Color = when (tone?.lowercase()) {
    "positive", "success", "green" -> Color(0xFF34A853)
    "warning", "amber", "caution" -> Color(0xFFFBBC04)
    "negative", "danger", "error", "red" -> Color(0xFFEA4335)
    else -> Color(0xFF8AB4F8)
}

private fun badgeColors(tone: String?): Pair<Color, Color> = when (tone?.lowercase()) {
    "positive", "success", "green" -> Color(0xFF1E3A2A) to Color(0xFF81C995)
    "warning", "amber", "caution" -> Color(0xFF3E3012) to Color(0xFFFDD663)
    "negative", "danger", "error", "red" -> Color(0xFF422020) to Color(0xFFF28B82)
    else -> Color(0xFF1F324D) to Color(0xFF8AB4F8)
}
