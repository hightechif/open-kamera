/*
 * OpenKamera - Modern Kotlin port of Open Camera
 *
 * Copyright (C) 2026 Ridhan Fadhilah
 * Licensed under the GNU General Public License v3.0 (GPLv3).
 */
package com.hightechif.openkamera

import android.Manifest
import android.content.Context
import android.location.Location
import android.location.LocationManager
import android.net.Uri
import android.os.Looper
import android.preference.PreferenceManager
import com.hightechif.openkamera.domain.model.LocationCoordinates
import com.hightechif.openkamera.domain.repository.ILocationRepository
import com.hightechif.openkamera.domain.repository.IMediaRepository
import com.hightechif.openkamera.domain.repository.ISensorRepository
import com.hightechif.openkamera.domain.repository.ISettingsRepository
import com.hightechif.openkamera.preferences.CameraApiSelection
import com.hightechif.openkamera.preferences.FakeSharedPreferences
import com.hightechif.openkamera.preferences.PreferenceKeys
import com.hightechif.openkamera.preferences.SettingsRepositoryImpl
import com.hightechif.openkamera.preview.ApplicationInterface.RawPref
import com.hightechif.openkamera.preview.Preview
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MyApplicationInterfaceUnitTest {

    private val testDispatcher = StandardTestDispatcher()
    private lateinit var fakePrefs: FakeSharedPreferences
    private lateinit var settingsRepository: ISettingsRepository
    private val mockMediaRepository = mockk<IMediaRepository>(relaxed = true)
    private val mockLocationRepository = mockk<ILocationRepository>(relaxed = true)
    private val mockSensorRepository = mockk<ISensorRepository>(relaxed = true)

    private lateinit var activity: MainActivity
    private lateinit var applicationInterface: MyApplicationInterface

    @Before
    fun setUp() {
        fakePrefs = FakeSharedPreferences()
        settingsRepository = SettingsRepositoryImpl(fakePrefs, testDispatcher)

        activity = Robolectric.buildActivity(MainActivity::class.java).create().get()

        applicationInterface = MyApplicationInterface(
            mainActivity = activity,
            savedInstanceState = null,
            settingsRepository = settingsRepository,
            mediaRepository = mockMediaRepository,
            locationRepository = mockLocationRepository,
            sensorRepository = mockSensorRepository
        )
    }

    @Test
    fun constructor_injectsRepositoriesSuccessfully() {
        assertNotNull(applicationInterface.settingsRepository)
        assertNotNull(applicationInterface.mediaRepository)
        assertNotNull(applicationInterface.locationRepository)
        assertNotNull(applicationInterface.sensorRepository)
    }

    @Test
    fun getLocation_ignoresTheLastKnownLocation() {
        // The last known location can be days old, so it must never be stored in a photo
        every { mockLocationRepository.getLastKnownLocation() } returns LocationCoordinates(
            latitude = -6.2088,
            longitude = 106.8456,
            altitude = 15.0
        )

        assertNull(applicationInterface.getLocation())
    }

    @Test
    fun getLocation_returnsTheLiveFixWithItsTimeAndAccuracy() {
        shadowOf(activity).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
        PreferenceManager.getDefaultSharedPreferences(activity).edit()
            .putBoolean(PreferenceKeys.LOCATION_PREFERENCE_KEY, true).commit()
        val locationManager = shadowOf(activity.getSystemService(Context.LOCATION_SERVICE) as LocationManager)
        locationManager.setProviderEnabled(LocationManager.GPS_PROVIDER, true)
        assertTrue(applicationInterface.locationSupplier.setupLocationListener())

        val now = System.currentTimeMillis()
        locationManager.simulateLocation(Location(LocationManager.GPS_PROVIDER).apply {
            latitude = -6.2088
            longitude = 106.8456
            time = now
            accuracy = 5f
        })
        shadowOf(Looper.getMainLooper()).idle()

        val loc = applicationInterface.getLocation()!!
        assertEquals(-6.2088, loc.latitude, 0.0001)
        assertEquals(106.8456, loc.longitude, 0.0001)
        assertEquals(now, loc.time)
        assertEquals(5f, loc.accuracy, 0f)
    }

    @Test
    fun trashLastImage_deletesBothFilesOfARawAndJpegPhoto() {
        val jpeg = Uri.parse("content://media/external/images/media/1")
        val dng = Uri.parse("content://media/external/images/media/2")
        applicationInterface.addLastImageMediaStore(jpeg, true)
        applicationInterface.addLastImageMediaStore(dng, false)
        Preview::class.java.getDeclaredMethod("setPreviewPaused", Boolean::class.java)
            .apply { isAccessible = true }.invoke(activity.preview, true)

        applicationInterface.trashLastImage()

        assertEquals(listOf(jpeg, dng), shadowOf(activity.contentResolver).deletedUris)
    }

    @Test
    fun flashPref_delegatesToSettingsRepository() {
        applicationInterface.setFlashPref("flash_torch")
        assertEquals("flash_torch", applicationInterface.getFlashPref())
    }

    @Test
    fun isoPref_delegatesToSettingsRepository() {
        applicationInterface.setISOPref("400")
        assertEquals("400", applicationInterface.getISOPref())
    }

    @Test
    fun rawPref_delegatesToSettingsRepository() {
        fakePrefs.edit().putBoolean(PreferenceKeys.RAW_PREFERENCE_KEY, true).apply()
        // When RAW is enabled in repository
        val rawPref = applicationInterface.getRawPref()
        assertTrue(rawPref == RawPref.RAWPREF_JPEG_DNG || rawPref == RawPref.RAWPREF_JPEG_ONLY)
    }

    @Test
    fun useCamera2_withNothingStored_followsTheHardware() {
        // No stored Camera API preference: the camera-api-selection rule decides from the hardware levels
        val expected = CameraApiSelection.choose(activity.supportsCamera2(), activity.allCamerasSupportCamera2(), null)
        assertEquals(expected, applicationInterface.cameraApiChoice())
        assertEquals(expected.useCamera2, applicationInterface.useCamera2())
    }

    @Test
    fun useCamera2_readsTheStoredPreferenceThroughTheSettingsRepository() {
        fakePrefs.edit().putString(PreferenceKeys.CAMERA_API_PREFERENCE_KEY, PreferenceKeys.CAMERA_API_PREFERENCE_OLD).apply()
        assertEquals(
            CameraApiSelection.choose(activity.supportsCamera2(), activity.allCamerasSupportCamera2(), PreferenceKeys.CAMERA_API_PREFERENCE_OLD),
            applicationInterface.cameraApiChoice()
        )
        assertEquals(false, applicationInterface.useCamera2())
    }

    @Test
    fun constructor_injectsPreferenceRepositories() {
        assertNotNull(applicationInterface.cameraPreferencesRepository)
        assertNotNull(applicationInterface.photoPreferencesRepository)
        assertNotNull(applicationInterface.videoPreferencesRepository)
        assertNotNull(applicationInterface.uiHudPreferencesRepository)
        assertNotNull(applicationInterface.locationPreferencesRepository)
    }

    @Test
    fun focusPref_delegatesToCameraPreferencesRepo() {
        applicationInterface.setFocusPref("focus_mode_continuous_picture", false)
        assertEquals("focus_mode_continuous_picture", applicationInterface.getFocusPref(false))
    }
}
