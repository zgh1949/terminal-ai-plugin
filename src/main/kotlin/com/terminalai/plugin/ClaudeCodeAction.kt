package com.terminalai.plugin

import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.actionSystem.PlatformDataKeys
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.vfs.VirtualFile

class ClaudeCodeAction : AnAction() {

    private val LOG = Logger.getInstance(ClaudeCodeAction::class.java)

    // 在 EDT 上读取数据并更新菜单状态；读取失败时保持菜单可见可用
    override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.EDT

    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project
        val target = resolveTargetDirectory(e)
        LOG.info("ClaudeCodeAction 触发: project=${project?.name}, target=${target?.path}")

        val projectPath = target?.path ?: project?.basePath
        if (projectPath == null) {
            TerminalLauncher.notify(project, "启动失败", "未获取到项目或目录信息，请先打开一个项目再试。")
            return
        }
        TerminalLauncher.launchTerminal(projectPath, "claude", project)
    }

    override fun update(e: AnActionEvent) {
        try {
            // 始终显示菜单项，避免因后台线程/数据上下文取不到目录而被静默隐藏
            e.presentation.isEnabledAndVisible = true
        } catch (t: Throwable) {
            LOG.warn("update() 失败，保持菜单可见", t)
            e.presentation.isEnabledAndVisible = true
        }
    }

    /**
     * 解析要打开的目标目录：
     * 1. 右键的是目录 → 用它本身
     * 2. 右键的是文件 → 用其父目录
     * 3. 都取不到 → 用项目根目录
     */
    private fun resolveTargetDirectory(e: AnActionEvent): VirtualFile? {
        val virtualFile = e.getData(PlatformDataKeys.VIRTUAL_FILE)
            ?: e.getData(CommonDataKeys.VIRTUAL_FILE)
        return when {
            virtualFile == null -> null
            virtualFile.isDirectory -> virtualFile
            else -> virtualFile.parent
        }
    }
}
