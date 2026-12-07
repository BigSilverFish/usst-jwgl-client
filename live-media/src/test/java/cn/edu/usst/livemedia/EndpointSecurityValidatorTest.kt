package cn.edu.usst.livemedia

import cn.edu.usst.livemedia.asr.EndpointSecurityValidator
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EndpointSecurityValidatorTest {

    @Test
    fun enforcesHttpsForPublicAndAllowsHttpForPrivateLanOrLoopback() {
        assertTrue(EndpointSecurityValidator.validate("https://api.siliconflow.cn/v1/audio/transcriptions").isValid)
        assertTrue(EndpointSecurityValidator.validate("wss://dashscope.aliyuncs.com/api-ws/v1/realtime").isValid)

        val lan192 = EndpointSecurityValidator.validate("http://192.168.1.100:8000/v1/audio/transcriptions")
        assertTrue(lan192.isValid && lan192.isPrivateOrLoopback)
        assertTrue(EndpointSecurityValidator.validate("http://10.20.30.40:8000/v1/audio/transcriptions").isValid)
        assertTrue(EndpointSecurityValidator.validate("http://172.16.5.2:8000/v1/audio/transcriptions").isValid)
        assertTrue(EndpointSecurityValidator.validate("http://127.0.0.1:8000/v1/audio/transcriptions").isValid)
        assertTrue(EndpointSecurityValidator.validate("http://localhost:8000/v1/audio/transcriptions").isValid)

        assertFalse(EndpointSecurityValidator.validate("http://api.openai.com/v1/audio/transcriptions").isValid)
        assertFalse(EndpointSecurityValidator.validate("http://8.8.8.8:8000/v1/audio/transcriptions").isValid)
        assertFalse(EndpointSecurityValidator.validate("http://172.32.0.1:8000/v1/audio/transcriptions").isValid)
        assertFalse(EndpointSecurityValidator.validate("ws://dashscope.aliyuncs.com/api-ws/v1/realtime").isValid)
    }
}
