package com.alradhy.worldwindow.infinity;

import android.content.Context;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import java.util.HashSet;
import java.util.List;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class ProjectorModeTest {
    @Test public void allCategoriesHaveTenDistinctLicensedScenes() throws Exception {
        ProjectorLibrary library = new ProjectorLibrary(RuntimeEnvironment.getApplication());
        assertEquals(11, library.categories.size());
        HashSet<String> ids = new HashSet<>();
        HashSet<String> urls = new HashSet<>();
        for (ProjectorLibrary.Category category : library.categories.values()) {
            assertEquals(10, category.scenes().size());
            assertFalse(category.query().trim().isEmpty());
            for (String id : category.scenes()) {
                assertTrue(id, ids.add(id));
                ProjectorLibrary.Scene scene = library.scenes.get(id);
                assertFalse(scene.credit().isEmpty());
                assertFalse(scene.license().isEmpty());
                assertTrue(scene.source().startsWith("https://"));
                if (scene.movie()) {
                    for (ProjectorLibrary.Variant variant : scene.variants()) {
                        assertTrue(variant.url(), urls.add(variant.url()));
                        assertTrue(variant.url().startsWith("https://") || variant.url().startsWith("asset:///"));
                    }
                } else {
                    assertTrue(scene.image(), urls.add(scene.image()));
                    assertTrue(scene.image().startsWith("https://") || scene.image().startsWith("asset:///"));
                }
            }
        }
        assertEquals(110, ids.size());
    }

    @Test public void projectorStateIsAdditiveAndProfilesAreIndependent() throws Exception {
        Context context = RuntimeEnvironment.getApplication();
        TvPresentation tv = new TvPresentation(context);
        tv.language(TvPresentation.ARABIC);
        ProjectorLibrary room = new ProjectorLibrary(context);
        String first = room.queue("ocean").get(0);
        String second = room.queue("ocean").get(1);
        room.toggleFavorite(first);
        assertTrue(room.createPlaylist("Sea"));
        assertFalse(room.createPlaylist("Sea"));
        room.addToPlaylist("Sea", first);
        room.addToPlaylist("Sea", first);
        room.addToPlaylist("Sea", second);
        room.putPlaylist("playlist:Sea", List.of(second, first));
        room.savePosition("playlist:Sea", first, 27_000);
        ProjectorLibrary reopened = new ProjectorLibrary(context);
        assertEquals(List.of(first), reopened.queue(ProjectorLibrary.FAVORITES));
        assertEquals(List.of(second, first), reopened.queue("playlist:Sea"));
        assertEquals(27_000, reopened.prefs.getLong("last_position", 0));
        assertEquals(TvPresentation.ARABIC, tv.language());

        ProjectorSettings settings = new ProjectorSettings(room.prefs);
        settings.tune("zoom", 140);
        settings.set("profile", 1);
        assertEquals(180, settings.setup().rotation());
        assertEquals(100, settings.setup().zoom());
        settings.tune("zoom", 130);
        settings.resetProjection();
        assertEquals(100, settings.setup().zoom());
        settings.set("profile", 0);
        assertEquals(140, settings.setup().zoom());
        assertEquals(0, settings.setup().rotation());
    }

    @Test public void fitFillStretchCropAndQuarterTurnUseCorrectAxes() {
        assertArrayEquals(new float[]{.75f, 1}, geometry(0, 0), .001f);
        assertArrayEquals(new float[]{1, 1.3333f}, geometry(1, 0), .001f);
        assertArrayEquals(new float[]{1, 1}, geometry(2, 0), .001f);
        assertArrayEquals(new float[]{1.2f, 1.6f}, geometry(3, 0), .001f);
        assertArrayEquals(new float[]{1, .421875f}, geometry(0, 90), .001f);
    }

    private static float[] geometry(int fit, int rotation) {
        return ProjectorScreen.geometry(16f / 9, 4f / 3,
            new ProjectorScreen.Setup(fit, rotation, false, false, 100, 0, 0, false, 100, 100, 100));
    }
}
