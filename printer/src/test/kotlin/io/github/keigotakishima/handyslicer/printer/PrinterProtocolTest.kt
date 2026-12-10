package io.github.keigotakishima.handyslicer.printer

import java.io.ByteArrayInputStream
import java.io.DataInputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class PrinterProtocolTest {
    @Test
    fun pasvPort() = assertEquals(50000, BambuFtp.parsePasvPort("227 Entering Passive Mode (192,168,1,5,195,80)."))

    @Test
    fun ssdpBambu() {
        val msg = "NOTIFY * HTTP/1.1\r\nHOST: 239.255.255.250:1990\r\nServer: UPnP/1.0\r\nLocation: 192.168.1.42\r\n" +
            "NT: urn:bambulab-com:device:3dprinter:1\r\nUSN: 03919C000000000\r\nDevModel.bambu.com: N2S\r\n" +
            "DevName.bambu.com: My A1\r\nDevConnect.bambu.com: lan\r\n\r\n"
        val p = assertNotNull(BambuDiscovery.parse(msg, "192.168.1.99"))
        assertEquals("192.168.1.42", p.ip)
        assertEquals("03919C000000000", p.serial)
        assertEquals("a1", BambuPrinter.appPrinterIdFor(p.model))
        assertEquals("My A1", p.name)
    }

    @Test
    fun ssdpOther() = assertNull(BambuDiscovery.parse("NOTIFY * HTTP/1.1\r\nNT: upnp:rootdevice\r\nUSN: uuid:x\r\n", "1.2.3.4"))

    @Test
    fun mqttPublishRoundTrip() {
        val payload = ByteArray(300) { 'a'.code.toByte() } // length needs two bytes
        val packet = BambuMqtt.publishPacket("device/X/request", payload)
        val (type, body) = BambuMqtt.readPacket(DataInputStream(ByteArrayInputStream(packet)))
        assertEquals(3, type)
        assertEquals(2 + "device/X/request".length + 300, body.size)
    }
}
