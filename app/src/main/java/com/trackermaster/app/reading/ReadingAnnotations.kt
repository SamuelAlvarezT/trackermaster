package com.trackermaster.app.reading

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.trackermaster.core.database.ReadingBookmark
import com.trackermaster.core.database.ReadingNote

@Composable
internal fun ReadingAnnotations(
    notes: List<ReadingNote>,
    bookmarks: List<ReadingBookmark>,
    onDismiss: () -> Unit,
    onEdit: (ReadingNote) -> Unit,
    onOpenNote: (ReadingNote) -> Unit,
    onOpenBookmark: (ReadingBookmark) -> Unit,
    onNewNote: () -> Unit,
    onSaveBookmark: (String) -> Unit,
    onDeleteBookmark: (String) -> Unit,
) {
    var showBookmarks by remember { mutableStateOf(false) }
    var namingBookmark by remember { mutableStateOf(false) }
    var removal by remember { mutableStateOf<ReadingBookmark?>(null) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Anotaciones") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(!showBookmarks, { showBookmarks = false }, { Text("Notas") })
                    FilterChip(showBookmarks, { showBookmarks = true }, { Text("Marcadores") })
                }
                LazyColumn(Modifier.heightIn(max = 288.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (showBookmarks) {
                        if (bookmarks.isEmpty()) item { Text("Aún no hay marcadores.") }
                        items(bookmarks, key = { it.id }) { bookmark ->
                            OutlinedCard(onClick = { onOpenBookmark(bookmark) }, modifier = Modifier.fillMaxWidth()) {
                                Column(Modifier.padding(12.dp)) {
                                    Text(bookmark.label)
                                    Row {
                                        TextButton({ onOpenBookmark(bookmark) }) { Text("Ir al marcador") }
                                        TextButton({ removal = bookmark }) { Text("Eliminar") }
                                    }
                                }
                            }
                        }
                    } else {
                        if (notes.isEmpty()) item { Text("Aún no hay notas.") }
                        items(notes, key = { it.id }) { note ->
                            OutlinedCard(onClick = { onEdit(note) }, modifier = Modifier.fillMaxWidth()) {
                                Column(Modifier.padding(12.dp)) {
                                    Text(note.note.ifBlank { note.quotation }, maxLines = 3)
                                    if (note.section >= 0) TextButton({ onOpenNote(note) }) {
                                        Text("Ir a ${note.section + 1}")
                                    }
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            if (showBookmarks) TextButton({ namingBookmark = true }) { Text("Marcar aquí") }
            else TextButton(onNewNote) { Text("Nueva nota") }
        },
        dismissButton = { TextButton(onDismiss) { Text("Cerrar") } },
    )
    if (namingBookmark) {
        var label by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { namingBookmark = false },
            title = { Text("Nuevo marcador") },
            text = { OutlinedTextField(label, { label = it.take(120) }, label = { Text("Nombre") }, singleLine = true) },
            confirmButton = {
                TextButton({ onSaveBookmark(label.trim()); namingBookmark = false }, enabled = label.isNotBlank()) {
                    Text("Guardar marcador")
                }
            },
            dismissButton = { TextButton({ namingBookmark = false }) { Text("Cancelar") } },
        )
    }
    removal?.let { bookmark ->
        AlertDialog(
            onDismissRequest = { removal = null },
            title = { Text("¿Eliminar el marcador?") },
            text = { Text(bookmark.label) },
            confirmButton = {
                TextButton({ onDeleteBookmark(bookmark.id); removal = null }) { Text("Eliminar") }
            },
            dismissButton = { TextButton({ removal = null }) { Text("Cancelar") } },
        )
    }
}
