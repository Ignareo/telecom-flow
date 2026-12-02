package com.keke.telecomflow.cache

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * RawCache 判据（PLAN §8 / §16.1 / §16.3 / N6）。
 *
 * 断言全部落在**文件系统状态**上：enabled=false / 空串必须「目标不存在」而不是「报告已跳过」；
 * 写成功必须真实可读回；任何失败路径都不得留下 `.tmp` 残留、不得抛异常。
 */
class RawCacheTest {

    @get:Rule
    val folder = TemporaryFolder()

    private fun target(): File = File(folder.newFolder(), "last_raw.json")

    private fun tmpOf(target: File): File = File(target.parentFile, target.name + RawCache.TMP_SUFFIX)

    @Test
    fun enabled_writesRawBody() {
        val file = target()
        RawCache(file, enabled = true).save("""{"a":1}""")

        assertTrue("enabled=true 必须落盘", file.isFile)
        assertEquals("""{"a":1}""", file.readText())
        assertFalse("成功路径不得留 .tmp", tmpOf(file).exists())
    }

    @Test
    fun disabled_writesNothing_andCreatesNoFile() {
        // 父目录也刻意不存在：disabled 时连目录都不该创建（release/releaseLike 零落盘）
        val file = File(folder.root, "sub/last_raw.json")
        RawCache(file, enabled = false).save("""{"a":1}""")

        assertFalse("enabled=false 不得落盘（release/releaseLike）", file.exists())
        assertFalse(tmpOf(file).exists())
        assertFalse("连父目录都不该被创建", file.parentFile!!.exists())
    }

    @Test
    fun emptyRaw_writesNothing_evenWhenEnabled() {
        val file = target()
        RawCache(file, enabled = true).save("")

        assertFalse("空响应不得写文件", file.exists())
        assertFalse(tmpOf(file).exists())
    }

    @Test
    fun secondSave_overwritesPreviousContent() {
        val file = target()
        val cache = RawCache(file, enabled = true)
        cache.save("first")
        cache.save("second")

        assertEquals("必须是「最后一次响应」而不是追加/首写生效", "second", file.readText())
        assertFalse(tmpOf(file).exists())
    }

    @Test
    fun unwritableTarget_doesNotThrow_andLeavesNoTmp() {
        // 把父路径做成普通文件 → mkdirs/写临时文件必然失败；异常必须被吞掉
        val blocker = File(folder.newFolder(), "blocker")
        assertTrue(blocker.createNewFile())
        val file = File(blocker, "last_raw.json")

        RawCache(file, enabled = true).save("""{"a":1}""")   // 不抛即通过

        assertFalse(file.exists())
        assertFalse(tmpOf(file).exists())
    }

    @Test
    fun existingNonEmptyDirectoryInTheWay_doesNotThrow_andLeavesNoTmp() {
        // 目标被非空目录占用：删目标失败、rename 失败 → 只记日志放弃，不抛、不留 .tmp
        val file = target()
        assertTrue(file.mkdirs())
        assertTrue(File(file, "keep").createNewFile())

        RawCache(file, enabled = true).save("""{"a":1}""")

        assertTrue("目标（非空目录）不得被删", file.isDirectory)
        assertTrue(File(file, "keep").exists())
        assertFalse("失败路径不得留 .tmp", tmpOf(file).exists())
    }
}
