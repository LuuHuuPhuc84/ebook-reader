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
                    Toast.makeText(this, "Đã chuyển $migrated cuốn sách từ máy vào hồ sơ $email", Toast.LENGTH_SHORT).show()
                }
            }
            updateAccountUi(account)
            refreshLastSyncText()
            runGoogleDriveSync(account)
        } catch (e: ApiException) {
            val msg = if (e.statusCode == 10) {
                "Lỗi cấu hình OAuth (mã 10): cần thêm SHA-1 của APK vào Google Cloud Console. Bạn có thể dùng mục Sao lưu .zip bên dưới ngay lập tức!"
            } else {
                "Đăng nhập Google thất bại (mã ${e.statusCode})."
            }
            tvSyncStatus.text = msg
            Toast.makeText(this, "Không đăng nhập được Google (mã ${e.statusCode})", Toast.LENGTH_LONG).show()
        }
    }

    private val createBackupLauncher = registerForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        if (uri == null) return@registerForActivityResult
        setBusy(true, if (pendingIncludeBooks) "Đang sao lưu kèm file sách…" else "Đang sao lưu tiến độ…")
        executor.execute {
            try {
                var count = 0
                contentResolver.openOutputStream(uri)?.use { out ->
                    count = syncManager.exportBackupZip(out, pendingIncludeBooks)
                }
                saveLastSync("Sao lưu .zip")
                runOnUiThread {
                    setBusy(false, "Đã sao lưu thành công ($count mục). Bạn có thể lưu file này lên Google Drive!")
                    Toast.makeText(this, "Đã tạo bản sao lưu thành công", Toast.LENGTH_SHORT).show()
                }
            } catch (e: Exception) {
                runOnUiThread {
                    setBusy(false, "Sao lưu thất bại: ${e.message}")
                }
            }
        }
    }

    private val restoreBackupLauncher = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@registerForActivityResult
        setBusy(true, "Đang khôi phục dữ liệu…")
        executor.execute {
            try {
                var restored = 0
                contentResolver.openInputStream(uri)?.use { input ->
                    restored = syncManager.importBackupZip(input)
                }
                saveLastSync("Khôi phục .zip")
                runOnUiThread {
                    setBusy(false, "Đã khôi phục xong ($restored mục). Quay lại thư viện để xem!")
                    Toast.makeText(this, "Khôi phục thành công", Toast.LENGTH_SHORT).show()
                }
            } catch (e: Exception) {
                runOnUiThread {
                    setBusy(false, "Khôi phục thất bại: ${e.message}")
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
                tvSyncStatus.text = "Đã đăng xuất và quay về hồ sơ cục bộ trên máy (dữ liệu của từng tài khoản vẫn giữ riêng)."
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
            tvGoogleAccount.text = "Hồ sơ riêng: $email"
            btnGoogleSync.text = "Đồng bộ ngay"
            btnGoogleSignOut.visibility = View.VISIBLE
        } else {
            tvGoogleAccount.text = "Đang dùng hồ sơ trên máy (chưa đăng nhập Google)"
            btnGoogleSync.text = "Đăng nhập Google & Đồng bộ"
            btnGoogleSignOut.visibility = View.GONE
        }
    }

    private fun runGoogleDriveSync(account: GoogleSignInAccount) {
        val gAccount = account.account ?: run {
            tvSyncStatus.text = "Không lấy được thông tin tài khoản Google."
            return
        }
        setBusy(true, "Đang đồng bộ với Google Drive…")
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
                    setBusy(false, "Đồng bộ Drive lỗi: ${e.message}")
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
        tvLastSync.text = if (last != null) "Lần đồng bộ cuối: $last" else "Lần đồng bộ cuối: chưa có"
    }
}
