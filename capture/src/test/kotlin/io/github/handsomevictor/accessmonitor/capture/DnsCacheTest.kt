package io.github.handsomevictor.accessmonitor.capture

import io.github.handsomevictor.accessmonitor.core.net.IpAddress
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

/** 域名查询的应答和连接怎么对上。 */
class DnsCacheTest {

    private fun ip(text: String): IpAddress = IpAddress.parse(text)!!
    private fun uid(value: Int) = UidSource { value }

    @Test
    fun `从应答里学到地址对应的域名 - A 和 AAAA 都认，顺着别名记在最初查的名字上`() {
        val cache = DnsCache()
        val v6 = ByteArray(16).also { it[0] = 0x20; it[1] = 0x01; it[2] = 0x0d; it[3] = 0xb8.toByte(); it[15] = 1 }
        val response = DnsSamples.message(
            "www.example.com",
            listOf(
                DnsSamples.cname("www.example.com", "edge.example.net"),
                DnsSamples.a("edge.example.net", 192, 0, 2, 10),
                DnsSamples.a("edge.example.net", 192, 0, 2, 11),
                DnsSamples.aaaa("edge.example.net", v6),
            ),
        )
        assertEquals(3, cache.learn(response, 0, response.size, uid(10123)))
        // 应用问的是 www.example.com，连过去的地址就显示成它，不是中间的别名。
        assertEquals("www.example.com", cache.nameFor(ip("192.0.2.10"), 10123))
        assertEquals("www.example.com", cache.nameFor(ip("192.0.2.11"), 10123))
        assertEquals("www.example.com", cache.nameFor(ip("2001:db8::1"), 10123))
        assertNull(cache.nameFor(ip("192.0.2.12"), 10123))
        assertEquals(3, cache.size)
    }

    @Test
    fun `查询、读不懂的、放在数组中间的 - 只认应答，按给的范围读`() {
        val cache = DnsCache()
        val query = DnsSamples.message("example.com", listOf(DnsSamples.a("example.com", 192, 0, 2, 1)), response = false)
        assertEquals(0, cache.learn(query, 0, query.size, uid(1)))
        assertEquals(0, cache.learn(byteArrayOf(1, 2, 3), 0, 3, uid(1)))
        assertEquals(0, cache.learn(ByteArray(0), 0, 0, uid(1)))
        assertEquals(0, cache.size)
        // 应答前后还有别的字节。
        val response = DnsSamples.message("example.com", listOf(DnsSamples.a("example.com", 192, 0, 2, 1)))
        val padded = ByteArray(7) + response + ByteArray(9)
        assertEquals(1, cache.learn(padded, 7, response.size, uid(1)))
        assertEquals("example.com", cache.nameFor(ip("192.0.2.1"), 1))
    }

    @Test
    fun `名字不是合规矩的域名 - 不记`() {
        val cache = DnsCache()
        // 只有一段的名字（比如局域网里的主机名）不是一个能公开解析的域名，`Hostnames.normalize` 认不认由它定；
        // 这里只核对: 它不认的，表里就没有。
        val response = DnsSamples.message("bad_name!", listOf(DnsSamples.a("bad_name!", 192, 0, 2, 1)))
        cache.learn(response, 0, response.size, uid(1))
        val expected = io.github.handsomevictor.accessmonitor.core.net.Hostnames.normalize("bad_name!")
        assertEquals(expected, cache.nameFor(ip("192.0.2.1"), 1))
        assertNull(expected)
    }

    @Test
    fun `一个地址对应几个域名 - 先用同一个 UID 自己查到的，再用别人最近查到的`() {
        val cache = DnsCache()
        val address = ip("198.51.100.7")
        cache.put(address, "first.example", uid(10001))
        cache.put(address, "second.example", uid(10002))
        cache.put(address, "third.example", uid(10003))
        // 各人自己查到的。
        assertEquals("first.example", cache.nameFor(address, 10001))
        assertEquals("second.example", cache.nameFor(address, 10002))
        // 自己没查过（用的是系统缓存里别人刚查的结果）: 取最近的那个。
        assertEquals("third.example", cache.nameFor(address, 10999))
        // 归属不知道的连接: 也取最近的，不去和"不知道"的 UID 对。
        cache.put(address, "unknown.example", uid(FlowRecorder.UNKNOWN_UID))
        assertEquals("unknown.example", cache.nameFor(address, FlowRecorder.UNKNOWN_UID))
        assertEquals("first.example", cache.nameFor(address, 10001))
    }

    @Test
    fun `同一个 UID 查到过几个 - 取最近的；归属是事后才查到的也对得上`() {
        val cache = DnsCache()
        val address = ip("198.51.100.7")
        cache.put(address, "old.example", uid(10001))
        cache.put(address, "new.example", uid(10001))
        assertEquals("new.example", cache.nameFor(address, 10001))

        // 应答回来的时候那条查询的归属还没查到，后来才查到。
        var owner = FlowRecorder.UNKNOWN_UID
        val late = UidSource { owner }
        val other = ip("198.51.100.8")
        cache.put(other, "mine.example", late)
        cache.put(other, "theirs.example", uid(10002))
        assertEquals("theirs.example", cache.nameFor(other, 10005))
        owner = 10005
        assertEquals("mine.example", cache.nameFor(other, 10005))
    }

    @Test
    fun `同一个域名同一条流重复来 - 不重复记；每个地址只留最近的几个`() {
        val cache = DnsCache(maxNamesPerAddress = 2)
        val address = ip("198.51.100.7")
        val asker = uid(10001)
        cache.put(address, "a.example", asker)
        cache.put(address, "b.example", uid(10002))
        cache.put(address, "a.example", asker)
        // a 被挪到了最前面，b 还在。
        assertEquals("a.example", cache.nameFor(address, 10999))
        assertEquals("b.example", cache.nameFor(address, 10002))
        // 再来一个: 最旧的 b 被挤掉。
        cache.put(address, "c.example", uid(10003))
        assertEquals("c.example", cache.nameFor(address, 10002))
        assertEquals("a.example", cache.nameFor(address, 10001))
    }

    @Test
    fun `地址太多 - 丢掉最久没用到的`() {
        val cache = DnsCache(maxAddresses = 2)
        cache.put(ip("192.0.2.1"), "one.example", uid(1))
        cache.put(ip("192.0.2.2"), "two.example", uid(1))
        // 用一下第一个，它就不是最久没用到的了。
        assertEquals("one.example", cache.nameFor(ip("192.0.2.1"), 1))
        cache.put(ip("192.0.2.3"), "three.example", uid(1))
        assertEquals(2, cache.size)
        assertNull(cache.nameFor(ip("192.0.2.2"), 1))
        assertEquals("one.example", cache.nameFor(ip("192.0.2.1"), 1))
        assertEquals("three.example", cache.nameFor(ip("192.0.2.3"), 1))
        assertThrows(IllegalArgumentException::class.java) { DnsCache(maxAddresses = 0) }
        assertThrows(IllegalArgumentException::class.java) { DnsCache(maxNamesPerAddress = 0) }
    }
}
