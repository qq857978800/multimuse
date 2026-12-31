package com.multimuse.app

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.widget.Toast
import androidx.core.content.FileProvider
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * In-app update: on open (and from Settings -> 检查更新) fetch a small JSON
 * manifest, compare versionCode, and if newer let the user tap 更新 to
 * download the APK inside the app, verify its SHA-256 against the manifest,
 * then hand it to the system installer for an overwrite install (same
 * signature, login data kept). Never installs silently: the user confirms
 * the update dialog and the system installer screen.
 *
 * Manifest format:
 * {"versionCode":4,"versionName":"1.0.3","apkUrl":"https://…/MultiMuse-1.0.3.apk",
 *  "sha256":"<hex>","notes":"更新说明"}
 *
 * 发布流程见 README「自动更新发布」。清单与 APK（base64 文本，
 * apkUrl 以 .b64 结尾时下载后解码）都托管在 GitHub 公开仓库，
 * sha256 校验的是解码后的 APK。
 */
object UpdateChecker {

    // 清单托管在 GitHub 公开仓库 qq857978800/multimuse（raw 直链）。
    const val UPDATE_MANIFEST_URL =
        "https://raw.githubusercontent.com/qq857978800/multimuse/main/update.json"

    private val main = Handler(Looper.getMainLooper())

    fun currentVersionCode(a: Activity): Long = try {
        val pi = a.packageManager.getPackageInfo(a.packageName, 0)
        if (Build.VERSION.SDK_INT >= 28) pi.longVersionCode else pi.versionCode.toLong()
    } catch (e: Exception) {
        0L
    }

    fun currentVersionName(a: Activity): String = try {
        a.packageManager.getPackageInfo(a.packageName, 0).versionName ?: "?"
    } catch (e: Exception) {
        "?"
    }

    private fun configured(): Boolean = !UPDATE_MANIFEST_URL.contains("example.com")

    /** manual=true shows feedback for every outcome; auto stays quiet unless
     *  a newer version exists. */
    fun check(activity: Activity, manual: Boolean, log: (String) -> Unit) {
        if (!configured()) {
            log("自动更新：清单地址未配置，跳过检查")
            if (manual) toast(activity, "更新服务还没配置好，稍后再试")
            return
        }
        if (manual) toast(activity, "正在检查更新…")
        Thread {
            try {
                val json = fetchText(UPDATE_MANIFEST_URL)
                val m = JSONObject(json)
                val newCode = m.optLong("versionCode", 0)
                val newName = m.optString("versionName", "")
                val apkUrl = m.optString("apkUrl", "")
                val sha = m.optString("sha256", "").lowercase()
                val notes = m.optString("notes", "")
                main.post {
                    if (activity.isFinishing || activity.isDestroyed) return@post
                    if (newCode > currentVersionCode(activity) && apkUrl.startsWith("https://")) {
                        log("自动更新：发现新版 $newName")
                        AlertDialog.Builder(activity)
                            .setTitle("有新版本 $newName")
                            .setMessage(
                                (if (notes.isNotBlank()) notes + "\n\n" else "") +
                                    "点「立即更新」会在 App 内下载并安装，登录和数据都保留。"
                            )
                            .setPositiveButton("立即更新") { _, _ ->
                                downloadAndInstall(activity, apkUrl, sha, log)
                            }
                            .setNegativeButton("以后再说", null)
                            .show()
                    } else {
                        log("自动更新：已是最新版")
                        if (manual) toast(activity, "已是最新版 ${currentVersionName(activity)}")
                    }
                }
            } catch (e: Exception) {
                log("自动更新：检查失败 ${e.message}")
                if (manual) main.post { toast(activity, "检查更新失败，看看网络再试") }
            }
        }.start()
    }

    private fun downloadAndInstall(
        activity: Activity, apkUrl: String, expectedSha: String, log: (String) -> Unit
    ) {
        // First time the user must allow "install unknown apps" for MultiMuse.
        if (Build.VERSION.SDK_INT >= 26 &&
            !activity.packageManager.canRequestPackageInstalls()
        ) {
            AlertDialog.Builder(activity)
                .setTitle("先允许安装")
                .setMessage("第一次自动更新，需要允许 MultiMuse 安装应用。点「去设置」打开开关，回来再点一次检查更新。")
                .setPositiveButton("去设置") { _, _ ->
                    try {
                        activity.startActivity(
                            Intent(
                                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                                Uri.parse("package:" + activity.packageName)
                            )
                        )
                    } catch (e: Exception) {
                        toast(activity, "打不开设置页，请到系统设置里手动允许")
                    }
                }
                .setNegativeButton("取消", null)
                .show()
            return
        }
        val progress = AlertDialog.Builder(activity)
            .setTitle("正在下载更新")
            .setMessage("下载中，请稍等…")
            .setCancelable(false)
            .show()
        Thread {
            try {
                val dir = File(activity.cacheDir, "update").apply { mkdirs() }
                val apk = File(dir, "MultiMuse-update.apk")
                val digest = MessageDigest.getInstance("SHA-256")
                val conn = (URL(apkUrl).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 15000
                    readTimeout = 60000
                    setRequestProperty("User-Agent", "MultiMuse-Android")
                }
                val raw = conn.inputStream.use { input ->
                    val chunks = ArrayList<ByteArray>()
                    val buf = ByteArray(64 * 1024)
                    var total = 0L
                    val len = conn.contentLengthLong
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        chunks.add(buf.copyOf(n))
                        total += n
                        if (len > 0) {
                            val pct = (total * 100 / len).toInt()
                            main.post { progress.setMessage("已下载 $pct%") }
                        }
                    }
                    val all = ByteArray(total.toInt())
                    var off = 0
                    for (c in chunks) { c.copyInto(all, off); off += c.size }
                    all
                }
                // GitHub 仓库里 APK 以 base64 文本存放（.b64），下载后解码。
                val apkBytes = if (apkUrl.endsWith(".b64")) {
                    android.util.Base64.decode(raw, android.util.Base64.DEFAULT)
                } else raw
                apk.writeBytes(apkBytes)
                digest.update(apkBytes)
                val actual = digest.digest().joinToString("") { "%02x".format(it) }
                main.post {
                    progress.dismiss()
                    if (activity.isFinishing || activity.isDestroyed) return@post
                    if (expectedSha.isNotBlank() && actual != expectedSha) {
                        log("自动更新：下载文件校验不通过，已放弃安装")
                        apk.delete()
                        AlertDialog.Builder(activity)
                            .setTitle("更新包校验不通过")
                            .setMessage("下载的文件和清单对不上，为安全起见没有安装。可以稍后再试一次。")
                            .setPositiveButton("知道了", null)
                            .show()
                        return@post
                    }
                    log("自动更新：下载完成，调起系统安装")
                    val uri = FileProvider.getUriForFile(
                        activity, activity.packageName + ".fileprovider", apk
                    )
                    val intent = Intent(Intent.ACTION_VIEW).apply {
                        setDataAndType(uri, "application/vnd.android.package-archive")
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    try {
                        activity.startActivity(intent)
                    } catch (e: Exception) {
                        toast(activity, "调不起系统安装器，更新包已下载但未安装")
                    }
                }
            } catch (e: Exception) {
                log("自动更新：下载失败 ${e.message}")
                main.post {
                    progress.dismiss()
                    if (!activity.isFinishing && !activity.isDestroyed) {
                        toast(activity, "下载更新失败，看看网络再试")
                    }
                }
            }
        }.start()
    }

    private fun fetchText(url: String): String {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 10000
            readTimeout = 15000
            setRequestProperty("User-Agent", "MultiMuse-Android")
            setRequestProperty("Cache-Control", "no-cache")
        }
        return conn.inputStream.bufferedReader().use { it.readText() }
    }

    private fun toast(a: Activity, msg: String) {
        Toast.makeText(a, msg, Toast.LENGTH_SHORT).show()
    }
}
