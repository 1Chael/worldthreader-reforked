package no2.worldthreader.thread;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import no2.worldthreader.WorldThreaderMod;
import no2.worldthreader.WorldThreaderMixinPlugin;
import no2.worldthreader.common.WorldThreaderConfig;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

@Timeout(20)
class ModIdConsistencyTest {
    private static final String ID = "worldthreader_reforked";

    @Test
    void fabricMixinConfigResourcesAndJavaIdsAreConsistent() throws Exception {
        JsonObject fabric = JsonParser.parseString(Files.readString(Path.of("src/main/resources/fabric.mod.json"))).getAsJsonObject();
        assertEquals(ID, WorldThreaderMod.MOD_ID);
        assertEquals(ID, fabric.get("id").getAsString());
        assertEquals("Worldthreader Reforked", fabric.get("name").getAsString());
        assertEquals(ID + ".mixins.json", fabric.getAsJsonArray("mixins").get(0).getAsString());
        assertEquals(ID + ".accesswidener", fabric.get("accessWidener").getAsString());
        assertTrue(Files.isRegularFile(Path.of("src/main/resources", ID + ".mixins.json")));
        assertTrue(Files.isRegularFile(Path.of("src/main/resources", ID + ".accesswidener")));
        assertTrue(Files.isRegularFile(Path.of("src/main/resources", fabric.get("icon").getAsString())));
        assertTrue(Files.isRegularFile(Path.of("src/main/resources", ID + ".mixins.json")));
        assertEquals(ID + ".json", WorldThreaderConfig.CONFIG_NAME);
        assertEquals(ID + "-compat.json", WorldThreaderMixinPlugin.CONFIG_NAME);
        assertTrue(Files.isRegularFile(Path.of("src/main/resources", ID + "-compat.json")));
        assertEquals(1, fabric.getAsJsonObject("conflicts").get("worldthreader").getAsString().length());
        assertEquals("*", fabric.getAsJsonObject("conflicts").get("worldthreader").getAsString());

        String mixinSource = Files.readString(Path.of("src/main/resources", ID + ".mixins.json"));
        JsonObject mixins = JsonParser.parseString(mixinSource).getAsJsonObject();
        assertFalse(mixins.getAsJsonArray("mixins").isEmpty());
    }

    @Test
    void legacySavedWorldthreaderActiveFalseMigratesOnlyWhenNoNewConfigExists() throws Exception {
        Path missing = Files.createTempDirectory("worldthreader-reforked").resolve(ID + ".json");
        assertFalse(WorldThreaderConfig.read(missing, false).activeAtStart());
        assertTrue(WorldThreaderConfig.read(missing, true).activeAtStart());
        Path present = Files.createTempFile("worldthreader-reforked", ".json"); Files.writeString(present, "{\"activeAtStart\":true}");
        assertTrue(WorldThreaderConfig.read(present, false).activeAtStart());

        String gamerules = Files.readString(Path.of("src/main/java/no2/worldthreader/init/ModGameRules.java"));
        assertTrue(gamerules.contains("Identifier.fromNamespaceAndPath(\"worldthreader\", \"active\")"));
        assertTrue(gamerules.contains("@Deprecated"));
    }
}
