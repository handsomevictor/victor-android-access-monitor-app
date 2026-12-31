package io.github.handsomevictor.accessmonitor.capture

import java.io.ByteArrayOutputStream

/** 测试用: 造一个最简单的域名查询应答（一个问题，若干条 A / AAAA / CNAME 记录）。 */
internal object DnsSamples {

    const val TYPE_A = 1
    const val TYPE_CNAME = 5
    const val TYPE_AAAA = 28

    /** 一条应答记录: 哪个名字、哪种类型、内容（A 是 4 个字节，AAAA 是 16 个，CNAME 是另一个名字）。 */
    class Record(val name: String, val type: Int, val address: ByteArray? = null, val target: String? = null)

    fun a(name: String, vararg address: Int) = Record(name, TYPE_A, address = ByteArray(address.size) { address[it].toByte() })

    fun aaaa(name: String, address: ByteArray) = Record(name, TYPE_AAAA, address = address)

    fun cname(name: String, target: String) = Record(name, TYPE_CNAME, target = target)

    /** [response] 为 false 时造的是查询（没有应答位）。 */
    fun message(question: String, records: List<Record>, response: Boolean = true, id: Int = 0x1234): ByteArray {
        val out = ByteArrayOutputStream()
        fun u16(value: Int) {
            out.write(value ushr 8 and 0xFF)
            out.write(value and 0xFF)
        }
        fun name(text: String) {
            for (label in text.split('.')) {
                out.write(label.length)
                out.write(label.toByteArray(Charsets.US_ASCII))
            }
            out.write(0)
        }
        u16(id)
        u16(if (response) 0x8180 else 0x0100)
        u16(1)
        u16(records.size)
        u16(0)
        u16(0)
        name(question)
        u16(TYPE_A)
        u16(1)
        for (record in records) {
            name(record.name)
            u16(record.type)
            u16(1)
            u16(0)
            u16(60)
            val data = ByteArrayOutputStream()
            if (record.target != null) {
                for (label in record.target.split('.')) {
                    data.write(label.length)
                    data.write(label.toByteArray(Charsets.US_ASCII))
                }
                data.write(0)
            } else {
                data.write(record.address!!)
            }
            u16(data.size())
            out.write(data.toByteArray())
        }
        return out.toByteArray()
    }
}
