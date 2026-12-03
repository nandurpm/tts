package studio.tamil.voice

import android.app.Application
import android.content.Context
import androidx.room.Room
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.HiltAndroidApp
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton
import studio.tamil.voice.data.*

@HiltAndroidApp class StudioApp : Application()

@Module
@InstallIn(SingletonComponent::class)
object StorageModule {
    @Provides
    @Singleton
    fun database(@ApplicationContext c: Context): StudioDatabase =
        Room.databaseBuilder(c, StudioDatabase::class.java, "voice-studio.db").build()

    @Provides fun dao(db: StudioDatabase): StudioDao = db.dao()
}
