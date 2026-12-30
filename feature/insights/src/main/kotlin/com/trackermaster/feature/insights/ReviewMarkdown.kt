package com.trackermaster.feature.insights

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

internal fun normalizedReviewLine(line:String)=line.replace(Regex("^(#{1,6})\\s*(?=\\S)"),"$1 ")
private fun inlineMarkdown(text:String)=buildAnnotatedString {
 val pattern=Regex("\\*\\*(.+?)\\*\\*|__(.+?)__")
 var end=0
 for(match in pattern.findAll(text)) {
   append(text.substring(end,match.range.first))
   withStyle(SpanStyle(fontWeight=FontWeight.Bold)) { append(match.groupValues[1].ifEmpty { match.groupValues[2] }) }
   end=match.range.last+1
 }
 append(text.substring(end))
}
@Composable
internal fun ReviewMarkdown(source:String) {
 Column(verticalArrangement=Arrangement.spacedBy(6.dp)) {
    source.lineSequence().forEach { raw ->
       val line=normalizedReviewLine(raw.trim())
       val heading=Regex("^(#{1,6})\\s+(.+)$").matchEntire(line)
       val bullet=Regex("^[-*+•]\\s+(.+)$").matchEntire(line)
       val number=Regex("^(\\d+[.)])\\s*(.+)$").matchEntire(line)
       when {
          heading!=null -> Text(inlineMarkdown(heading.groupValues[2]),style=MaterialTheme.typography.titleMedium,fontWeight=FontWeight.Bold,modifier=Modifier.padding(top=8.dp))
          bullet!=null -> Row { Text("•  ");Text(inlineMarkdown(bullet.groupValues[1]),Modifier.weight(1f)) }
          number!=null -> Row { Text(number.groupValues[1]+"  ");Text(inlineMarkdown(number.groupValues[2]),Modifier.weight(1f)) }
          line.isNotEmpty() -> Text(inlineMarkdown(line))
       }
    }
 }
}
