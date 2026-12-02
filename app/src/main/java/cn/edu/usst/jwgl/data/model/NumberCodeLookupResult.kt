package cn.edu.usst.jwgl.data.model

sealed class NumberCodeLookupResult {
    data class Found(val code: String, val rollcallId: Long, val courseId: Long) : NumberCodeLookupResult()
    data class Unavailable(val isTerminal: Boolean, val message: String) : NumberCodeLookupResult()
}
