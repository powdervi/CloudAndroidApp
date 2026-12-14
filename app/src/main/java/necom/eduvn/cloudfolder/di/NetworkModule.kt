package necom.eduvn.cloudfolder.di

import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import necom.eduvn.cloudfolder.data.remote.ApiConfig
import necom.eduvn.cloudfolder.data.remote.ApiService
import necom.eduvn.cloudfolder.data.remote.AuthInterceptor
import necom.eduvn.cloudfolder.data.remote.SessionStore
import necom.eduvn.cloudfolder.data.remote.TokenAuthenticator
import okhttp3.OkHttpClient
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory
import java.util.concurrent.TimeUnit
import javax.inject.Singleton

// Nơi duy nhất tạo OkHttpClient/Retrofit. Cùng một OkHttpClient dùng cho API, tải file và Coil,
// để mọi request tới backend đều có Bearer token và tự refresh khi hết hạn.
// Không bật log body: tránh ghi token/mật khẩu ra logcat.
@Module
@InstallIn(SingletonComponent::class)
object NetworkModule {

    @Provides
    @Singleton
    fun provideOkHttpClient(sessions: SessionStore, @dagger.hilt.android.qualifiers.ApplicationContext context: android.content.Context): OkHttpClient {
        val base = OkHttpClient.Builder()
             .followRedirects(false)
            .retryOnConnectionFailure(false)
            .connectTimeout(15, TimeUnit.SECONDS)
            // Gemini trên server có thể mất vài chục giây để trả lời.
            .readTimeout(120, TimeUnit.SECONDS)
            .writeTimeout(120, TimeUnit.SECONDS)
            .build()
        return base.newBuilder()
            .addInterceptor(AuthInterceptor(sessions, context))
            .authenticator(TokenAuthenticator(sessions, refreshClient = base))
            .build()
    }

    @Provides
    @Singleton
    fun provideApiService(client: OkHttpClient, sessions: SessionStore): ApiService =
        Retrofit.Builder()
            .baseUrl(ApiConfig.baseUrl)
            .callFactory { request ->
                val origin = necom.eduvn.cloudfolder.data.remote.Origin(sessions.current()?.sessionId.orEmpty())
                client.newCall(request.newBuilder().tag(origin.javaClass, origin).build())
            }
            .addConverterFactory(GsonConverterFactory.create())
            .build()
            .create(ApiService::class.java)
}
