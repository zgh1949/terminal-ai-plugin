package com.terminalai.plugin

import com.intellij.notification.NotificationGroupManager
import com.intellij.notification.NotificationType
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.SystemInfo
import java.io.File
import java.nio.charset.Charset

object TerminalLauncher {

    private val LOG = Logger.getInstance(TerminalLauncher::class.java)

    fun launchTerminal(projectPath: String, command: String, project: Project?) {
        LOG.info("启动终端: 目录=$projectPath 命令=$command")
        ApplicationManager.getApplication().executeOnPooledThread {
            try {
                val projectDir = File(projectPath)
                if (!projectDir.exists() || !projectDir.isDirectory) {
                    LOG.warn("启动失败：目录不存在 $projectPath")
                    notify(project, "启动失败：目录不存在", "无法启动终端：目录不存在或不可访问。\n$projectPath")
                    return@executeOnPooledThread
                }

                if (!isCommandAvailable(command)) {
                    LOG.warn("启动失败：系统 PATH 中找不到命令 $command")
                    notify(
                        project,
                        "未找到命令：$command",
                        "系统 PATH 中找不到 \"$command\"，无法在终端中启动。\n\n" +
                            "请先安装 $command，并确保其已加入系统 PATH；安装后需要重启 IDE 才能生效。"
                    )
                    return@executeOnPooledThread
                }

                when {
                    SystemInfo.isWindows -> launchWindows(projectDir, command, project)
                    SystemInfo.isMac -> launchMac(projectDir, command)
                    SystemInfo.isLinux -> launchLinux(projectDir, command)
                    else -> {
                        LOG.warn("启动失败：不支持的平台")
                        notify(project, "启动失败：不支持的平台", "当前操作系统不受该插件支持。")
                    }
                }
            } catch (e: Exception) {
                LOG.error("启动终端失败: $command @ $projectPath", e)
                notify(
                    project,
                    "启动终端失败",
                    "${e.message ?: e.javaClass.simpleName}\n\n如果刚升级过 PowerShell 或 Windows Terminal，请检查安装与 PATH 配置。"
                )
            }
        }
    }

    private fun launchWindows(projectDir: File, command: String, project: Project?) {
        val wtPath = findWindowsTerminal()
        val pwshPath = findPwsh()
        LOG.info("Windows 启动: wt=$wtPath pwsh=$pwshPath")

        // 策略：
        // 1. 优先 Windows Terminal（wt.exe 是 GUI 应用，从 Java 直接启动会弹可见窗口，
        //    在窗口里运行 pwsh/命令，体验最好）。
        // 2. 商店版 pwsh 是 0 字节 app execution alias，Java 直接启动它进程会运行但
        //    不创建可见窗口，因此用 `cmd /c start cmd /k` 包裹来保证窗口可见。
        // 3. 最后兜底：cmd 直接打开。
        if (wtPath != null) {
            try {
                val script = createLaunchScript(projectDir, command)
                val process = start(
                    projectDir, wtPath, "-d", projectDir.absolutePath,
                    "pwsh.exe", "-NoProfile", "-ExecutionPolicy", "Bypass", "-NoExit", "-File", script.absolutePath
                )
                // wt.exe 是 launcher：它启动 WindowsTerminal.exe 后自己会退出，
                // 因此不能用 isAlive 判断成功，等 3 秒确认窗口已创建。
                Thread.sleep(3000)
                LOG.info("已通过 Windows Terminal 启动 $command")
                return
            } catch (e: Exception) {
                LOG.warn("Windows Terminal 启动失败，改用 PowerShell/cmd", e)
                notify(project, "Windows Terminal 启动失败", "已改用 PowerShell 窗口打开：\n${e.message}")
            }
        }

        // 其次：用 cmd /c start cmd /k 包裹 pwsh，保证弹出可见窗口
        if (pwshPath != null) {
            try {
                val script = createLaunchScript(projectDir, command)
                // start cmd /k "pwsh.exe -NoExit -File script" 会新开一个可见 cmd 窗口，
                // 窗口内运行 pwsh 执行脚本（脚本里会 cd 到目标目录并运行 opencode/claude）
                val cmdLine = "pwsh.exe -NoProfile -ExecutionPolicy Bypass -NoExit -File \"${script.absolutePath}\""
                start(projectDir, "cmd.exe", "/c", "start", "cmd.exe", "/k", cmdLine)
                Thread.sleep(2000)
                LOG.info("已通过 PowerShell 启动 $command")
                return
            } catch (e: Exception) {
                LOG.warn("PowerShell 启动失败，改用 cmd 直接打开", e)
                notify(project, "PowerShell 启动失败", "已改用 cmd 窗口打开：\n${e.message}")
            }
        }

        // 回退：原始 cmd 方式（保证始终能打开可见窗口）
        LOG.info("使用 cmd 打开终端: $command @ ${projectDir.absolutePath}")
        val cmdCommands = """cd /d "${projectDir.absolutePath}" && echo [$command] && $command && pause"""
        start(projectDir, "cmd.exe", "/c", "start", "cmd.exe", "/k", cmdCommands)
    }

    private fun findWindowsTerminal(): String? {
        // wt.exe 是 WindowsApps 目录下的 app execution alias（0 字节 reparse point），
        // Java 的 File.exists() 对这类文件返回 false，必须改用目录列表检测。
        val localAppData = System.getenv("LOCALAPPDATA")
        if (localAppData != null) {
            val appsDir = File(localAppData, "Microsoft\\WindowsApps")
            if (appsDir.isDirectory) {
                val wtFiles = appsDir.listFiles { _, name -> name.equals("wt.exe", ignoreCase = true) }
                if (!wtFiles.isNullOrEmpty()) return wtFiles[0].absolutePath
            }
        }
        // 回退：where 查找（使用系统默认编码读取输出，避免中文路径乱码）
        return try {
            val charset = Charset.forName(System.getProperty("sun.jnu.encoding") ?: "GBK")
            val result = ProcessBuilder("where", "wt").start()
            result.inputStream.bufferedReader(charset).use { reader ->
                reader.readLine()?.trim()?.takeIf { it.isNotEmpty() }
            }
        } catch (e: Exception) {
            null
        }
    }

    private fun start(projectDir: File, exe: String, vararg args: String): Process {
        return ProcessBuilder(listOf(exe) + args.toList()).directory(projectDir).start()
    }

    private fun createLaunchScript(projectDir: File, command: String): File {
        val script = File(System.getProperty("java.io.tmpdir"), "terminal_ai_launch_${System.nanoTime()}.ps1")
        script.writeText(
            """
            Set-Location -LiteralPath '${projectDir.absolutePath.replace("'", "''")}'
            Write-Host '>>> $command'
            $command
            """.trimIndent()
        )
        script.deleteOnExit()
        return script
    }

    private fun findPwsh(): String? {
        // 1) 标准 MSI 安装路径
        val candidates = listOf(
            File("C:\\Program Files\\PowerShell\\7\\pwsh.exe"),
            File("C:\\Program Files (x86)\\PowerShell\\7\\pwsh.exe")
        )
        for (file in candidates) {
            if (file.exists()) return file.absolutePath
        }
        // 2) 商店版：用户目录下的 app execution alias（%LOCALAPPDATA%\Microsoft\WindowsApps\pwsh.exe）。
        //    它与 wt.exe 一样是 0 字节 reparse point，Java 的 File.exists() 会返回 false，
        //    因此用目录列表检测；启动时配合 cmd /c start 即可正常解析。
        val localAppData = System.getenv("LOCALAPPDATA")
        if (localAppData != null) {
            val appsDir = File(localAppData, "Microsoft\\WindowsApps")
            if (appsDir.isDirectory) {
                val pwshFiles = appsDir.listFiles { _, name -> name.equals("pwsh.exe", ignoreCase = true) }
                if (!pwshFiles.isNullOrEmpty()) return pwshFiles[0].absolutePath
            }
        }
        // 3) 从 PATH 查找（使用系统默认编码读取输出，避免中文路径乱码）
        try {
            val charset = Charset.forName(System.getProperty("sun.jnu.encoding") ?: "GBK")
            val result = ProcessBuilder("where", "pwsh").start()
            val fromWhere = result.inputStream.bufferedReader(charset).use { reader ->
                reader.readLine()?.trim()?.takeIf { it.isNotBlank() }
            }
            if (fromWhere != null && File(fromWhere).exists()) return fromWhere
        } catch (e: Exception) {
            // ignore
        }
        // 4) 微软商店版：查询真实安装位置并拼接 pwsh.exe
        return try {
            val result = ProcessBuilder(
                "powershell.exe", "-NoProfile", "-NonInteractive", "-Command",
                "(Get-AppxPackage Microsoft.PowerShell).InstallLocation"
            ).start()
            val location = result.inputStream.bufferedReader().use { it.readLine()?.trim() }
            if (location.isNullOrBlank()) {
                null
            } else {
                val realPwsh = File(location, "pwsh.exe")
                if (realPwsh.exists()) realPwsh.absolutePath else null
            }
        } catch (e: Exception) {
            null
        }
    }

    private fun isCommandAvailable(command: String): Boolean = try {
        val probe = if (SystemInfo.isWindows) ProcessBuilder("where", command) else ProcessBuilder("which", command)
        val process = probe.start()
        val found = process.inputStream.bufferedReader().use { it.readText().isNotBlank() }
        process.waitFor()
        found
    } catch (e: Exception) {
        LOG.warn("检测命令 $command 时出错", e)
        false
    }

    private fun createMacCommand(projectDir: File, command: String): ProcessBuilder {
        return ProcessBuilder(
            "osascript",
            "-e",
            """tell application "Terminal"
                do script "cd '${projectDir.absolutePath}' && echo '$command' && $command && exec /bin/bash"
                activate
            end tell"""
        )
    }

    private fun launchMac(projectDir: File, command: String) {
        start(projectDir, createMacCommand(projectDir, command))
    }

    private fun createLinuxCommand(projectDir: File, command: String): ProcessBuilder {
        val bashCommand = """cd '${projectDir.absolutePath}' && echo '$command' && $command && exec /bin/bash"""
        return listOf(
            "gnome-terminal" to listOf("--working-directory=${projectDir.absolutePath}", "--", "bash", "-c", bashCommand),
            "konsole" to listOf("--workdir", projectDir.absolutePath, "-e", "bash", "-c", bashCommand),
            "xfce4-terminal" to listOf("--working-directory=${projectDir.absolutePath}", "-e", "bash", "-c", bashCommand),
            "xterm" to listOf("-e", "bash", "-c", bashCommand)
        ).firstOrNull { (terminal, _) ->
            try {
                ProcessBuilder("which", terminal).start().waitFor() == 0
            } catch (e: Exception) {
                false
            }
        }?.let { (_, args) ->
            ProcessBuilder(args)
        } ?: ProcessBuilder("xterm", "-e", "bash", "-c", bashCommand)
    }

    private fun launchLinux(projectDir: File, command: String) {
        start(projectDir, createLinuxCommand(projectDir, command))
    }

    private fun start(projectDir: File, builder: ProcessBuilder) {
        builder.directory(projectDir).start()
    }

    fun notify(project: Project?, title: String, content: String) {
        // 通知必须在 EDT 上显示，否则可能被 IDE 吞掉；同时始终写日志，方便排查
        LOG.warn("[$title] $content")
        try {
            val notification = NotificationGroupManager.getInstance()
                .getNotificationGroup("TerminalAI.Launcher")
                .createNotification(title, content, NotificationType.ERROR)
            val app = ApplicationManager.getApplication()
            if (app.isDispatchThread) {
                notification.notify(project)
            } else {
                app.invokeLater { notification.notify(project) }
            }
        } catch (e: Exception) {
            LOG.error("Failed to show notification: $title", e)
        }
    }
}
