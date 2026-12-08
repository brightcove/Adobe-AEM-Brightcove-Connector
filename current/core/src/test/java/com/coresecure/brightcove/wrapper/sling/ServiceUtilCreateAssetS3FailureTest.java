package com.coresecure.brightcove.wrapper.sling;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.lang.reflect.Field;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import com.coresecure.brightcove.wrapper.BrightcoveAPI;
import com.coresecure.brightcove.wrapper.api.CmsAPI;
import com.coresecure.brightcove.wrapper.objects.Video;
import com.coresecure.brightcove.wrapper.utils.Constants;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;

/**
 * Pins BCON-339: the two S3 upload helpers must keep opposite delete behaviour on failure.
 *
 * <p>{@code createAssetS3} is only ever called with the id of a video that already exists (text
 * track upload from the Admin tool, original rendition / poster / thumbnail re-upload), so a
 * failure must never delete that video. {@code createVideoS3} created the video in the same call,
 * so it must still delete it. Without the second pin a later "clean up the leftover delete" edit
 * could turn the fix into a leak of half-created videos.</p>
 *
 * <p>Harness: {@code ServiceUtil}'s constructor resolves the OSGi {@link ConfigurationGrabber}
 * ({@code new BrightcoveAPI(account_id)}), which does not exist in a unit test, so the instance is
 * a {@code CALLS_REAL_METHODS} mock (Objenesis, constructor skipped) with the private
 * {@code brAPI} field replaced by a mocked {@code CmsAPI}. Same seam as
 * {@code BrcApiActionDispatchTest} and {@code ServiceUtilTagIsolationTest}.</p>
 *
 * <p>What the catch block is reachable through here: a throwing {@code getIngestURL}, and an
 * unavailable account configuration (the real NPE from {@code ServiceUtil.getConfigurationGrabber}
 * outside OSGi). The S3 PUT itself cannot throw out of {@code S3UploadUtil.uploadToUrl}, which
 * swallows every exception and reports false (pinned by {@code S3UploadUtilTest}), and the
 * configuration lookup that precedes it fails first in a unit test. All of them land in the same
 * catch block, which is the block that used to call {@code deleteVideo}.</p>
 */
class ServiceUtilCreateAssetS3FailureTest {

    private static final String ACCOUNT = "1234567890001";
    private static final String EXISTING_VIDEO = "bcExistingVideo0001";
    private static final String NEW_VIDEO = "bcNewVideo0001";

    private CmsAPI cms;
    private ServiceUtil serviceUtil;

    @BeforeEach
    void setUp() throws Exception {
        cms = mock(CmsAPI.class);
        BrightcoveAPI brAPI = new BrightcoveAPI("client", "secret", ACCOUNT, null);
        set(BrightcoveAPI.class, brAPI, "cms", cms);
        serviceUtil = mock(ServiceUtil.class, Mockito.CALLS_REAL_METHODS);
        set(ServiceUtil.class, serviceUtil, "brAPI", brAPI);
    }

    private static void set(Class<?> owner, Object target, String name, Object value) throws Exception {
        Field f = owner.getDeclaredField(name);
        f.setAccessible(true);
        f.set(target, value);
    }

    private static InputStream payload() {
        return new ByteArrayInputStream("WEBVTT\n\n00:00.000 --> 00:01.000\nhello\n".getBytes());
    }

    /** The shape CmsAPI.getIngestURL answers with, so the try block gets past the first call. */
    private static ObjectNode ingestUrlResponse() {
        ObjectNode n = JsonNodeFactory.instance.objectNode();
        n.put(Constants.BUCKET, "bucket");
        n.put(Constants.OBJECT_KEY, "object-key");
        n.put(Constants.API_REQUEST_URL, "https://example.test/api-request");
        n.put(Constants.SIGNED_URL, "https://127.0.0.1:1/never-reached");
        return n;
    }

    @Test
    void createAssetS3DoesNotDeleteTheExistingVideoWhenTheIngestUrlFetchFails() {
        when(cms.getIngestURL(eq(EXISTING_VIDEO), anyString()))
                .thenThrow(new IllegalStateException("ingest url lookup failed"));

        ObjectNode result = serviceUtil.createAssetS3(EXISTING_VIDEO, "track.vtt", payload());

        assertFalse(result.get(Constants.SENT).asBoolean(), "the caller must still see the failure");
        assertTrue(result.has(Constants.ERROR), "the caller must still see why: " + result);
        verify(cms, never()).deleteVideo(anyString());
    }

    @Test
    void createAssetS3DoesNotDeleteTheExistingVideoWhenTheConfigurationLookupFails() {
        when(cms.getIngestURL(eq(EXISTING_VIDEO), anyString())).thenReturn(ingestUrlResponse());

        ObjectNode result = serviceUtil.createAssetS3(EXISTING_VIDEO, "track.vtt", payload());

        // The ERROR field is only written from the catch, so its presence proves the call failed
        // there rather than completing the upload path.
        assertTrue(result.has(Constants.ERROR), "expected the failure path: " + result);
        assertFalse(result.get(Constants.SENT).asBoolean());
        verify(cms, never()).deleteVideo(anyString());
    }

    @Test
    void createAssetS3NamesTheFailureWithoutRelyingOnTheStackTrace() {
        when(cms.getIngestURL(eq(EXISTING_VIDEO), anyString()))
                .thenThrow(new IllegalStateException("ingest url lookup failed"));

        ObjectNode result = serviceUtil.createAssetS3(EXISTING_VIDEO, "track.vtt", payload());

        String error = result.get(Constants.ERROR).asText();
        assertTrue(error.contains("createAssetS3"),
                "ERROR must name the helper, was: " + error);
        assertTrue(error.contains("IllegalStateException"),
                "ERROR must name the exception type, was: " + error);
    }

    @Test
    void createAssetS3StillAnswersWhenTheFailureCarriesNoStackTrace() {
        // e.getStackTrace()[0] on a trace-less throwable threw AIOOBE out of the catch block, so
        // the caller got a 500 instead of a failed-upload result.
        IllegalStateException traceless = new IllegalStateException("no trace");
        traceless.setStackTrace(new StackTraceElement[0]);
        when(cms.getIngestURL(eq(EXISTING_VIDEO), anyString())).thenAnswer(inv -> {
            throw traceless;
        });

        ObjectNode result = assertDoesNotThrow(
                () -> serviceUtil.createAssetS3(EXISTING_VIDEO, "track.vtt", payload()));

        assertFalse(result.get(Constants.SENT).asBoolean());
        assertTrue(result.has(Constants.ERROR), "expected the failure path: " + result);
        verify(cms, never()).deleteVideo(anyString());
    }

    @Test
    void createVideoS3StillDeletesTheVideoItJustCreatedWhenTheIngestUrlFetchFails() {
        ObjectNode created = JsonNodeFactory.instance.objectNode();
        created.put(Constants.ID, NEW_VIDEO);
        when(cms.createVideo(any(Video.class))).thenReturn(created);
        when(cms.getIngestURL(eq(NEW_VIDEO), anyString()))
                .thenThrow(new IllegalStateException("ingest url lookup failed"));

        ObjectNode result = serviceUtil.createVideoS3(new Video("asset.mp4"), "asset.mp4", payload());

        assertTrue(result.has(Constants.ERROR), "expected the failure path: " + result);
        verify(cms, times(1)).deleteVideo(NEW_VIDEO);
    }

    @Test
    void createVideoS3StatesSentFalseOnTheInnerCatch() {
        // BCON-339: the inner catch used to leave SENT unset. Absent already reads as false at every
        // caller, so this path was benign, but on the post-upload path SENT was put true before the
        // throw and the catch then deleted the video, so an unset SENT reported success for a video
        // that no longer existed. The catch must state SENT=false, not rely on it being absent.
        ObjectNode created = JsonNodeFactory.instance.objectNode();
        created.put(Constants.ID, NEW_VIDEO);
        when(cms.createVideo(any(Video.class))).thenReturn(created);
        when(cms.getIngestURL(eq(NEW_VIDEO), anyString()))
                .thenThrow(new IllegalStateException("ingest url lookup failed"));

        ObjectNode result = serviceUtil.createVideoS3(new Video("asset.mp4"), "asset.mp4", payload());

        assertTrue(result.has(Constants.SENT), "the failure must state SENT explicitly: " + result);
        assertFalse(result.get(Constants.SENT).asBoolean(),
                "a failed upload that deleted the video must not report SENT=true: " + result);
        assertTrue(result.has(Constants.ERROR), "expected the failure path: " + result);
    }

    @Test
    void createVideoS3LeavesTheVideoAloneWhenTheCreateItselfFails() {
        // createVideo answered without an id: nothing was created, so nothing may be deleted.
        when(cms.createVideo(any(Video.class))).thenReturn(JsonNodeFactory.instance.objectNode());

        ObjectNode result = serviceUtil.createVideoS3(new Video("asset.mp4"), "asset.mp4", payload());

        assertFalse(result.get(Constants.SENT).asBoolean());
        assertEquals("createVideo failed", result.get(Constants.ERROR).asText());
        verify(cms, never()).deleteVideo(anyString());
    }
}
