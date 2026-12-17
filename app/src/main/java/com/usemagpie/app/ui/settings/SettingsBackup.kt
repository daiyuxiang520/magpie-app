package com.usemagpie.app.ui.settings

import android.content.Context
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.usemagpie.app.R
import com.usemagpie.app.core.AppStrings
import com.usemagpie.app.core.ConfigBackup
import com.usemagpie.app.ui.theme.MagpieStatus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 「备份」区块：把设置 / 渠道 / 网关密钥导出成一个 JSON，或从备份写回。
 *
 * 两个按钮都用 SAF（CreateDocument / OpenDocument），拿到的是一次性 Uri，不需要任何存储权限。
 * 导入前必须过一次确认框：它会覆盖当前设置并合并渠道配置。
 *
 * 加密备份（开关默认关，老行为不变）：
 *  - 导出：开关开且密码非空 → [ConfigBackup.exportEncrypted]；否则走原来的 [ConfigBackup.exportTo]。
 *    密码为空时点导出直接提示，不静默降级成明文 —— 用户以为加密了其实没有，比不给导出更糟。
 *  - 导入：先把文件读成文本，用 [ConfigBackup.isEncrypted] 判断是否加密；加密的在确认框里
 *    要求填密码，再调 [ConfigBackup.importJson]（明文走同一条路，password 传 null）。
 *    不能用 [ConfigBackup.importFrom]：它不知道密码，加密文件进去只会解析失败。
 *
 * 导入是同步文件 IO，放 Dispatchers.IO，别卡住设置页的滚动。
 */
@Composable
internal fun BackupSection(ctx: Context, snackbar: SnackbarHostState, scope: CoroutineScope) {
    var pendingImport by remember { mutableStateOf<PendingBackup?>(null) }
    var busy by remember { mutableStateOf(false) }
    // 加密开关与密码只在内存里：不落盘，App 重启后要重填（避免把密码写进 prefs）
    var encrypt by remember { mutableStateOf(false) }
    var pwd by remember { mutableStateOf("") }

    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument(ConfigBackup.MIME),
    ) { uri ->
        if (uri != null) {
            val useEncrypt = encrypt
            val usePwd = pwd
            scope.launch {
                val msg = withContext(Dispatchers.IO) { exportBackup(ctx, uri, useEncrypt, usePwd) }
                snackbar.showSnackbar(msg)
            }
        }
    }

    val importLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            scope.launch {
                val loaded = withContext(Dispatchers.IO) { readBackup(ctx, uri) }
                if (loaded == null) {
                    snackbar.showSnackbar(AppStrings.g(R.string.settings_toast_read_backup_failed))
                } else {
                    pendingImport = loaded
                }
            }
        }
    }

    SectionCard(
        icon = Icons.Default.SaveAlt,
        title = stringResource(R.string.backup_title),
        hint = stringResource(R.string.backup_hint),
    ) {
        Text(
            stringResource(R.string.backup_desc),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        ToggleRow(
            label = stringResource(R.string.settings_backup_encrypt),
            hint = stringResource(R.string.settings_backup_encrypt_hint),
            checked = encrypt,
        ) { on ->
            encrypt = on
            if (!on) pwd = ""   // 关掉就清空，避免下次误用上次的密码
        }
        if (encrypt) {
            OutlinedTextField(
                value = pwd,
                onValueChange = { pwd = it },
                label = { Text(stringResource(R.string.settings_backup_password), style = MaterialTheme.typography.labelSmall) },
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                textStyle = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.fillMaxWidth(),
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                onClick = {
                    if (encrypt && pwd.isBlank()) {
                        scope.launch { snackbar.showSnackbar(AppStrings.g(R.string.settings_toast_set_password_first)) }
                    } else {
                        exportLauncher.launch(ConfigBackup.suggestedFileName())
                    }
                },
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.weight(1f),
            ) {
                Text(
                    if (encrypt) stringResource(R.string.settings_backup_export_encrypted) else stringResource(R.string.backup_export),
                    style = MaterialTheme.typography.labelMedium,
                    maxLines = 1,
                )
            }
            FilledTonalButton(
                onClick = { importLauncher.launch(arrayOf("application/json", "*/*")) },
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.weight(1f),
            ) { Text(stringResource(R.string.backup_import), style = MaterialTheme.typography.labelMedium, maxLines = 1) }
        }
        Text(
            if (encrypt) stringResource(R.string.settings_backup_pwd_note)
            else stringResource(R.string.backup_plaintext_warn),
            style = MaterialTheme.typography.labelSmall,
            color = if (encrypt) MaterialTheme.colorScheme.onSurfaceVariant else MagpieStatus.warning,
        )
    }

    val target = pendingImport
    if (target != null) {
        // 加密文件的密码：默认沿用卡片里已填的，也可以在弹窗里改
        var pwdInput by remember(target) { mutableStateOf(pwd) }
        val needPwd = target.encrypted
        AlertDialog(
            onDismissRequest = { if (!busy) pendingImport = null },
            title = { Text(stringResource(R.string.backup_import_confirm_title)) },
            text = {
                Column {
                    Text(stringResource(R.string.backup_import_confirm_msg))
                    if (needPwd) {
                        Spacer(Modifier.height(10.dp))
                        Text(
                            stringResource(R.string.settings_backup_pwd_prompt),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary,
                        )
                        Spacer(Modifier.height(6.dp))
                        OutlinedTextField(
                            value = pwdInput,
                            onValueChange = { pwdInput = it },
                            label = { Text(stringResource(R.string.settings_backup_password), style = MaterialTheme.typography.labelSmall) },
                            singleLine = true,
                            visualTransformation = PasswordVisualTransformation(),
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                            textStyle = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(
                    enabled = !busy && (!needPwd || pwdInput.isNotBlank()),
                    onClick = {
                        busy = true
                        val p = if (needPwd) pwdInput else null
                        scope.launch {
                            val r = withContext(Dispatchers.IO) {
                                ConfigBackup.importJson(ctx, target.text, p)
                            }
                            // 导入只是改了磁盘：网关的渠道表/密钥/面板 key 都是启动时读进内存的，
                            // 网关在跑就必须让它按新配置重启，否则下一次面板保存会把导入的配置写回去。
                            val restarted = r.ok && ConfigBackup.restartGatewayIfRunning(ctx)
                            busy = false
                            pendingImport = null
                            snackbar.showSnackbar(
                                when {
                                    !r.ok -> importFailText(ctx, r)
                                    restarted -> ctx.getString(R.string.backup_import_ok_restarted, r.summary())
                                    else -> ctx.getString(R.string.backup_import_ok, r.summary())
                                },
                            )
                        }
                    },
                ) {
                    Text(
                        if (busy) stringResource(R.string.backup_import_busy)
                        else stringResource(R.string.backup_import_confirm_ok),
                    )
                }
            },
            dismissButton = {
                TextButton(enabled = !busy, onClick = { pendingImport = null }) {
                    Text(stringResource(R.string.backup_cancel))
                }
            },
        )
    }
}

/** 已读进内存的待导入备份：文本 + 是否加密（密码在确认框里补）。 */
internal data class PendingBackup(val text: String, val encrypted: Boolean)

/** 读 SAF 文件并判断是否加密；读不出来返回 null。 */
internal fun readBackup(ctx: Context, uri: Uri): PendingBackup? = try {
    val text = ctx.contentResolver.openInputStream(uri)?.use {
        it.readBytes().toString(Charsets.UTF_8)
    }
    if (text == null) null else PendingBackup(text, ConfigBackup.isEncrypted(text))
} catch (_: Exception) {
    null
}

/**
 * 导出并写进 SAF 文件，返回给用户看的文案。
 * 明文走 [ConfigBackup.exportTo]（保留原来的「设置 8 项 · 渠道 N 个」提示），加密自己拼文本再写。
 */
internal fun exportBackup(ctx: Context, uri: Uri, encrypt: Boolean, pwd: String): String {
    if (!encrypt) {
        val r = ConfigBackup.exportTo(ctx, uri)
        return r.getOrNull()?.let { ctx.getString(R.string.backup_export_ok, it) }
            ?: ctx.getString(R.string.backup_export_fail, r.exceptionOrNull()?.message ?: AppStrings.g(R.string.settings_unknown_error))
    }
    val text = try {
        ConfigBackup.exportEncrypted(ctx, pwd)
    } catch (e: Exception) {
        return AppStrings.g(R.string.backup_export_fail, e.message ?: e.javaClass.simpleName)
    }
    val out = try {
        ctx.contentResolver.openOutputStream(uri, "wt")
    } catch (e: Exception) {
        null
    } ?: return AppStrings.g(R.string.settings_export_fail_write)
    return try {
        out.use { it.write(text.toByteArray(Charsets.UTF_8)) }
        AppStrings.g(R.string.settings_export_encrypted_ok)
    } catch (e: Exception) {
        AppStrings.g(R.string.backup_export_fail, e.message ?: e.javaClass.simpleName)
    }
}

/** 导入失败的文案：schema 不支持 / 解析失败 / 密码错误 / 读写失败。 */
internal fun importFailText(ctx: Context, r: ConfigBackup.ImportResult): String = when {
    r.fail == ConfigBackup.Fail.UNSUPPORTED -> ctx.getString(R.string.backup_import_schema, r.message)
    r.fail == ConfigBackup.Fail.PARSE -> ctx.getString(R.string.backup_import_parse, r.message)
    // 密码错误在 core 层也报 Fail.IO（「密码不正确或文件已损坏」），
    // 套「读取文件失败」会误导用户去查文件，这里原样透出
    r.message.contains("密码") -> AppStrings.g(R.string.settings_import_fail_msg, r.message)
    else -> ctx.getString(R.string.backup_import_io, r.message)
}
