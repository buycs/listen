package com.xunting.data.scanner

import java.math.BigInteger

/**
 * 自然排序比较器（Natural Sort）
 * 将字符串拆分为非数字块与数字块逐段比较：
 * - 数字块按数值大小比较（如 "Lesson 2.mp3" < "Lesson 10.mp3"）
 * - 非数字块忽略大小写比较
 * - 数值相同时按原始文本长度与字典序比较，保证严格弱序
 */
object NaturalOrderComparator : Comparator<String> {

    private val chunkRegex = Regex("(\\d+|\\D+)")

    override fun compare(a: String?, b: String?): Int {
        if (a === b) return 0
        if (a == null) return -1
        if (b == null) return 1

        val chunksA = chunkRegex.findAll(a).map { it.value }.toList()
        val chunksB = chunkRegex.findAll(b).map { it.value }.toList()
        val count = minOf(chunksA.size, chunksB.size)

        for (i in 0 until count) {
            val partA = chunksA[i]
            val partB = chunksB[i]
            val isNumA = partA[0].isDigit()
            val isNumB = partB[0].isDigit()

            val cmp = if (isNumA && isNumB) {
                val numCmp = BigInteger(partA).compareTo(BigInteger(partB))
                if (numCmp != 0) numCmp else partA.length.compareTo(partB.length)
            } else {
                partA.compareTo(partB, ignoreCase = true)
            }
            if (cmp != 0) return cmp
        }
        val sizeCmp = chunksA.size.compareTo(chunksB.size)
        return if (sizeCmp != 0) sizeCmp else a.compareTo(b)
    }
}
