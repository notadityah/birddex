package com.birddex.app.ui.components

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PhotoSaverTest {

    @get:Rule val tempFolder = TemporaryFolder()

    @Test fun mimeTypeFollowsTheS3KeysExtension() {
        assertEquals("image/jpeg", PhotoSaver.mimeTypeFor("images/u1/abc.jpg"))
        assertEquals("image/jpeg", PhotoSaver.mimeTypeFor("images/u1/abc.JPEG"))
        assertEquals("image/png", PhotoSaver.mimeTypeFor("images/u1/abc.png"))
        assertEquals("image/webp", PhotoSaver.mimeTypeFor("images/u1/abc.webp"))
    }

    @Test fun fileNameIsReadableAndKeepsTheExtension() {
        assertEquals(
            "BirdDex-house_sparrow-2026-08-06.jpg",
            PhotoSaver.fileName("house_sparrow", "2026-08-06", "images/u1/0b7e9c1d.jpg"),
        )
        assertEquals(
            "BirdDex-house_sparrow-2026-08-06.png",
            PhotoSaver.fileName("house_sparrow", "2026-08-06", "images/u1/0b7e9c1d.PNG"),
        )
    }

    @Test fun uniqueFileReturnsOriginalWhenUnused() {
        val dir = tempFolder.root
        val result = PhotoSaver.uniqueFile(dir, "BirdDex-house_sparrow-2026-08-06.jpg")
        assertEquals(File(dir, "BirdDex-house_sparrow-2026-08-06.jpg"), result)
    }

    @Test fun uniqueFileAppendsIncrementingSuffixWhenColliding() {
        val dir = tempFolder.root
        val base = "BirdDex-house_sparrow-2026-08-06.jpg"
        File(dir, base).createNewFile()

        val second = PhotoSaver.uniqueFile(dir, base)
        assertEquals(File(dir, "BirdDex-house_sparrow-2026-08-06-2.jpg"), second)
        second.createNewFile()

        val third = PhotoSaver.uniqueFile(dir, base)
        assertEquals(File(dir, "BirdDex-house_sparrow-2026-08-06-3.jpg"), third)
    }

    @Test fun uniqueFileHandlesNameWithoutExtension() {
        val dir = tempFolder.root
        File(dir, "photo").createNewFile()

        assertEquals(File(dir, "photo-2"), PhotoSaver.uniqueFile(dir, "photo"))
    }

    @Test fun uniqueFilePreservesMultipleDotsInStem() {
        val dir = tempFolder.root
        File(dir, "bird.v1.jpg").createNewFile()

        assertEquals(File(dir, "bird.v1-2.jpg"), PhotoSaver.uniqueFile(dir, "bird.v1.jpg"))
    }
}
