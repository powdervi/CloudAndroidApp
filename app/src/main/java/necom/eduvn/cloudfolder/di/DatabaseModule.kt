package necom.eduvn.cloudfolder.di

import android.content.Context
import androidx.room.Room
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import necom.eduvn.cloudfolder.data.local.CloudFolderDao
import necom.eduvn.cloudfolder.data.local.CloudFolderDatabase
import javax.inject.Qualifier
import javax.inject.Singleton

// Scope sống theo cả app, dùng cho việc chạy nền không gắn với màn hình nào
// (đồng bộ server -> Room, dọn dữ liệu khi đăng xuất).
@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class ApplicationScope

@Module
@InstallIn(SingletonComponent::class)
object DatabaseModule {

    @Provides
    @Singleton
    fun provideDatabase(@ApplicationContext context: Context): CloudFolderDatabase =
        Room.databaseBuilder(context, CloudFolderDatabase::class.java, "cloudfolder.db")
            .openHelperFactory(net.zetetic.database.sqlcipher.SupportOpenHelperFactory(
                necom.eduvn.cloudfolder.security.cacheKey(context)))
            .fallbackToDestructiveMigration()
            .build()

    @Provides
    fun provideDao(database: CloudFolderDatabase): CloudFolderDao = database.dao()

    @Provides
    @Singleton
    @ApplicationScope
    fun provideApplicationScope(): CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
}
