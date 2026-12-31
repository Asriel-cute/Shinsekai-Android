package com.dreemurr.shinsekai.voice

import okhttp3.MultipartBody
import okhttp3.RequestBody
import okhttp3.ResponseBody
import retrofit2.Call
import retrofit2.http.Body
import retrofit2.http.GET
import retrofit2.http.HeaderMap
import retrofit2.http.Multipart
import retrofit2.http.POST
import retrofit2.http.Part
import retrofit2.http.Streaming
import retrofit2.http.Url

// 云 TTS 简单请求：JSON POST 与 multipart 上传，路径由调用方按服务商拼接。
interface TtsApi {
    @POST
    fun post(
        @Url url: String,
        @HeaderMap headers: Map<String, String>,
        @Body body: RequestBody,
    ): Call<ResponseBody>

    // 阿里非流式合成返回 24h 时效音频链接；链接预签名，GET 不带 API Key。
    @Streaming
    @GET
    fun download(@Url url: String): Call<ResponseBody>

    // MiniMax 音频上传：purpose 表单字段 + 文件分片。
    @Multipart
    @POST
    fun upload(
        @Url url: String,
        @HeaderMap headers: Map<String, String>,
        @Part("purpose") purpose: RequestBody,
        @Part file: MultipartBody.Part,
    ): Call<ResponseBody>
}
