package takagi.ru.monica.keepass.kdx06a

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.viewmodel.compose.viewModel
import takagi.ru.monica.keepass.ActiveVaultPasswordPane
import takagi.ru.monica.keepass.ActiveVaultPasswordPaneActions
import takagi.ru.monica.keepass.ActiveVaultPasswordPaneState
import takagi.ru.monica.keepass.ActiveVaultPasswordReadViewModel
import takagi.ru.monica.ui.theme.MonicaTheme

/**
 * Debug-only device host for the KDX-06 active-vault slice.
 *
 * It renders the production [ActiveVaultPasswordPane] with the production
 * ViewModel/bridges in the main app process. KDX-06-A uses the read surface;
 * KDX-06-B drives the same host for create/edit/delete against the fictional
 * fixture. It is not part of the Release manifest and has no launcher or
 * navigation entry; instrumentation launches it after opening a fictional KDBX
 * through the explicit-credential runtime.
 */
class Kdx06aHostActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MonicaTheme {
                val readModel: ActiveVaultPasswordReadViewModel = viewModel {
                    ActiveVaultPasswordReadViewModel()
                }
                val state by readModel.state.collectAsState()
                val rows by readModel.rows.collectAsState()
                val query by readModel.query.collectAsState()
                val detail by readModel.detail.collectAsState()
                val writeState by readModel.writeState.collectAsState()
                Surface(Modifier.fillMaxSize()) {
                    ActiveVaultPasswordPane(
                        paneState = ActiveVaultPasswordPaneState(
                            readState = state,
                            rows = rows,
                            query = query,
                            detail = detail,
                            writeState = writeState,
                        ),
                        actions = ActiveVaultPasswordPaneActions(
                            onQueryChange = readModel::setQuery,
                            onOpenDetail = readModel::openDetail,
                            onCloseDetail = readModel::closeDetail,
                            onLock = readModel::lock,
                            onExit = readModel::exit,
                            onStartCreate = readModel::startCreate,
                            onStartEdit = readModel::startEdit,
                            onDraftChange = readModel::updateDraft,
                            onSave = readModel::save,
                            onCancelEditor = readModel::cancelEditor,
                            onRequestDelete = readModel::requestDelete,
                            onConfirmDelete = readModel::confirmDelete,
                            onCancelDelete = readModel::cancelDelete,
                            onRetry = readModel::retry,
                            onDismissFeedback = readModel::dismissFeedback,
                        ),
                    )
                }
            }
        }
    }
}
