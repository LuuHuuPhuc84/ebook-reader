package com.example.ebookreader

import android.os.Bundle
import android.view.View
import android.widget.Button
import android.widget.ImageButton
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import com.example.ebookreader.data.AccountStore
import com.example.ebookreader.data.SyncManager
import com.google.android.gms.auth.GoogleAuthUtil
import com.google.android.gms.auth.api.signin.GoogleSignIn
import com.google.android.gms.auth.api.signin.GoogleSignInAccount
import com.google.android.gms.auth.api.signin.GoogleSignInClient
import com.google.android.gms.auth.api.signin.GoogleSignInOptions
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.common.api.Scope
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

class SyncActivity : AppCompatActivity() {

    companion object {
        private const val DRIVE_SCOPE = "https://www.googleapis.com/auth/drive.file"
    }

    private lateinit var syncManager: SyncManager
    private lateinit var signInClient: GoogleSignInClient
    private val executor = Executors.newSingleThreadExecutor()

    private lateinit var tvGoogleAccount: TextView
    private lateinit var tvLastSync: TextView
    private lateinit var btnGoogleSync: Button
    private lateinit var btnGoogleSignOut: Button
    private lateinit var btnBackupProgress: Button
    private lateinit var btnBackupFull: Button
    private lateinit var btnRestoreBackup: Button
    private lateinit var syncProgress: ProgressBar
    private lateinit var tvSyncStatus: TextView

    private var pendingIncludeBooks = false

    private val signInLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val task = GoogleSignIn.getSignedInAccountFromIntent(result.data)
        try {
            val account = task.getResult(ApiException::class.java)
            val email = account.email
            if (!email.isNullOrBlank()) {
                AccountStore.setGoogleAccount(this, email, account.displayName)
                val migrated = AccountStore.migrateLocalToActiveIfEmpty(this)
                if (migrated > 0) {
                    Toast.makeText(this, getString(R.string.sync_migrated, migrated, email), Toast.LENGTH_SHORT).show()
                }
            }
            updateAccountUi(account)
            refreshLastSyncText()
            runGoogleDriveSync(account)
        } catch (e: ApiException) {
            val msg = if (e.statusCode == 10) {
                getString(R.string.sync_oauth_err_10)
            } else {
                getString(R.string.sync_oauth_err, e.statusCode)
            }
            tvSyncStatus.text = msg
            Toast.makeText(this, getString(R.string.sync_oauth_err, e.statusCode), Toast.LENGTH_LONG).show()
        }
    }

    private val createBackupLauncher = registerForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        if (uri == null) return@registerForActivityResult
        setBusy(true, if (pendingIncludeBooks) getString(R.string.sync_backing_up_full) else getString(R.string.sync_backing_up_prog))
        executor.execute {
            try {
                var count = 0
                contentResolver.openOutputStream(uri)?.use { out ->
                    count = syncManager.exportBackupZip(out, pendingIncludeBooks)
                }
                saveLastSync("ZIP")
                runOnUiThread {
                    setBusy(false, getString(R.string.sync_backup_ok, count))
                    Toast.makeText(this, getString(R.string.sync_backup_ok, count), Toast.LENGTH_SHORT).show()
                }
            } catch (e: Exception) {
                runOnUiThread {
                    setBusy(false, getString(R.string.sync_backup_err, e.message ?: ""))
                }
            }
        }
    }

    private val restoreBackupLauncher = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@registerForActivityResult
        setBusy(true, getString(R.string.sync_restoring))
        executor.execute {
            try {
                var restored = 0
                contentResolver.openInputStream(uri)?.use { input ->
                    restored = syncManager.importBackupZip(input)
                }
                saveLastSync("ZIP")
                runOnUiThread {
                    setBusy(false, getString(R.string.sync_restore_ok, restored))
                    Toast.makeText(this, getString(R.string.sync_restore_ok, restored), Toast.LENGTH_SHORT).show()
                }
            } catch (e: Exception) {
                runOnUiThread {
                    setBusy(false, getString(R.string.sync_restore_err, e.message ?: ""))
                }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_sync)

        syncManager = SyncManager(this)

        val gso = GoogleSignInOptions.Builder(GoogleSignInOptions.DEFAULT_SIGN_IN)
            .requestEmail()
            .requestScopes(Scope(DRIVE_SCOPE))
            .build()
        signInClient = GoogleSignIn.getClient(this, gso)

        findViewById<ImageButton>(R.id.btnSyncBack).setOnClickListener { finish() }
        tvGoogleAccount = findViewById(R.id.tvGoogleAccount)
        tvLastSync = findViewById(R.id.tvLastSync)
        btnGoogleSync = findViewById(R.id.btnGoogleSync)
        btnGoogleSignOut = findViewById(R.id.btnGoogleSignOut)
        btnBackupProgress = findViewById(R.id.btnBackupProgress)
        btnBackupFull = findViewById(R.id.btnBackupFull)
        btnRestoreBackup = findViewById(R.id.btnRestoreBackup)
        syncProgress = findViewById(R.id.syncProgress)
        tvSyncStatus = findViewById(R.id.tvSyncStatus)

        updateAccountUi(GoogleSignIn.getLastSignedInAccount(this))
        refreshLastSyncText()

        btnGoogleSync.setOnClickListener {
            val account = GoogleSignIn.getLastSignedInAccount(this)
            if (account != null && GoogleSignIn.hasPermissions(account, Scope(DRIVE_SCOPE))) {
                runGoogleDriveSync(account)
            } else {
                signInLauncher.launch(signInClient.signInIntent)
            }
        }

        btnGoogleSignOut.setOnClickListener {
            signInClient.signOut().addOnCompleteListener {
                AccountStore.switchToLocal(this)
                updateAccountUi(null)
                refreshLastSyncText()
                tvSyncStatus.text = getString(R.string.sync_signed_out)
            }
        }

        btnBackupProgress.setOnClickListener {
            pendingIncludeBooks = false
            val stamp = SimpleDateFormat("yyyyMMdd_HHmm", Locale.US).format(Date())
            createBackupLauncher.launch("eboox_progress_$stamp.zip")
        }

        btnBackupFull.setOnClickListener {
            pendingIncludeBooks = true
            val stamp = SimpleDateFormat("yyyyMMdd_HHmm", Locale.US).format(Date())
            createBackupLauncher.launch("eboox_full_$stamp.zip")
        }

        btnRestoreBackup.setOnClickListener {
            restoreBackupLauncher.launch(arrayOf("application/zip", "application/octet-stream", "*/*"))
        }
    }

    override fun onDestroy() {
        executor.shutdownNow()
        super.onDestroy()
    }

    private fun updateAccountUi(account: GoogleSignInAccount?) {
        if (account != null) {
            val email = account.email ?: account.displayName ?: "Google"
            if (!AccountStore.isSignedIn(this) && !account.email.isNullOrBlank()) {
                AccountStore.setGoogleAccount(this, account.email!!, account.displayName)
            }
            tvGoogleAccount.text = getString(R.string.sync_profile_google, email)
            btnGoogleSync.text = getString(R.string.sync_btn_now)
            btnGoogleSignOut.visibility = View.VISIBLE
        } else {
            tvGoogleAccount.text = getString(R.string.sync_profile_local)
            btnGoogleSync.text = getString(R.string.sync_btn_signin)
            btnGoogleSignOut.visibility = View.GONE
        }
    }

    private fun runGoogleDriveSync(account: GoogleSignInAccount) {
        val gAccount = account.account ?: run {
            tvSyncStatus.text = "Không lấy được thông tin tài khoản Google."
            return
        }
        setBusy(true, getString(R.string.sync_in_progress))
        executor.execute {
            try {
                val token = GoogleAuthUtil.getToken(this, gAccount, "oauth2:$DRIVE_SCOPE")
                val res = syncManager.syncWithGoogleDrive(token)
                saveLastSync("Google Drive")
                runOnUiThread {
                    setBusy(false, res.message)
                    Toast.makeText(this, res.message, Toast.LENGTH_SHORT).show()
                }
            } catch (e: Exception) {
                runOnUiThread {
                    setBusy(false, getString(R.string.sync_drive_err, e.message ?: ""))
                }
            }
        }
    }

    private fun setBusy(busy: Boolean, status: String) {
        syncProgress.visibility = if (busy) View.VISIBLE else View.GONE
        btnGoogleSync.isEnabled = !busy
        btnBackupProgress.isEnabled = !busy
        btnBackupFull.isEnabled = !busy
        btnRestoreBackup.isEnabled = !busy
        tvSyncStatus.text = status
    }

    private fun saveLastSync(method: String) {
        val time = SimpleDateFormat("dd/MM/yyyy HH:mm", Locale.getDefault()).format(Date())
        getSharedPreferences(AccountStore.syncPrefsName(this), MODE_PRIVATE)
            .edit()
            .putString("last_sync", "$time ($method)")
            .apply()
        runOnUiThread { refreshLastSyncText() }
    }

    private fun refreshLastSyncText() {
        val last = getSharedPreferences(AccountStore.syncPrefsName(this), MODE_PRIVATE).getString("last_sync", null)
        tvLastSync.text = if (last != null) getString(R.string.sync_last_some, last) else getString(R.string.sync_last_none)
    }
}
