package dotbook.ui

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import dotbook.app.Session
import dotbook.core.NotAnExport
import dotbook.core.Rec
import java.time.LocalDate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Copies of the journal that no server of Dotbook's has. */
@Composable
internal fun BackupPanel(session: Session) {
    val scope = rememberCoroutineScope()
    var found by remember { mutableStateOf<List<Rec>?>(null) }
    val big by
        produceState(false) {
            value = withContext(Dispatchers.IO) { runCatching { session.tooBigForBackup() }.getOrDefault(false) }
        }
    fun <T> run(problem: String, work: () -> T, then: (T) -> Unit) {
        scope.launch {
            try {
                then(withContext(Dispatchers.IO) { work() })
            } catch (e: CancellationException) {
                throw e
            } catch (_: NotAnExport) {
                session.say("That file is not a Dotbook export")
            } catch (_: Exception) { // what an app that gives out files can throw is up to that app
                session.say(problem)
            }
        }
    }
    val save =
        rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { to: Uri? ->
            if (to != null)
                run("The file could not be written", { session.saveTo(to) }) {
                    session.say("Your journal was exported")
                }
        }
    val open =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { from: Uri? ->
            if (from != null) run("The file could not be read", { session.readFile(from) }) { found = it }
        }
    Panel("Backup") {
        Column(Modifier.padding(vertical = Size.grid / 2)) {
            Text("Android's backup", style = Type.body)
            Quiet(
                if (big) "Your journal has grown too big for it. Export it now and then to have a copy."
                else
                    "Includes your journal, if backup is on in Android's settings. Google can't read it: your screen lock encrypts it, so it needs one."
            )
        }
        Hairline()
        Column(Modifier.padding(vertical = Size.grid / 2), Arrangement.spacedBy(Size.grid / 2)) {
            Column {
                Text("A file", style = Type.body)
                Quiet("Everything in your journal. The file is not encrypted.")
            }
            Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(Space.s), Alignment.CenterVertically) {
                Btn("Export", Modifier.weight(1f)) { save.launch("dotbook-${LocalDate.now()}.json") }
                // Some apps call the file text, or don't know.
                Btn("Import", Modifier.weight(1f)) { open.launch(arrayOf("*/*")) }
            }
        }
    }
    found?.let { recs ->
        Sheet({ found = null }) {
            Text("Import this file?", style = Type.title)
            Text(
                "It is added to the journal you have here. Where both have the same entry, the later edit stays.",
                Modifier.padding(vertical = Space.m),
                style = Type.body,
            )
            Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(Space.s, Alignment.End)) {
                Btn("Cancel") { found = null }
                Btn("Import", primary = true) {
                    found = null
                    val store = session.journal?.store ?: return@Btn
                    run("The file could not be added", { store.bring(recs) }) {
                        session.say(if (it == 0) "Everything in it was here already" else "The file was added")
                    }
                }
            }
        }
    }
}
