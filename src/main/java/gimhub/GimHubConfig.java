package gimhub;

import net.runelite.client.config.Config;
import net.runelite.client.config.ConfigGroup;
import net.runelite.client.config.ConfigItem;
import net.runelite.client.config.ConfigSection;

@ConfigGroup("GimHub")
public interface GimHubConfig extends Config {
    @ConfigSection(
            name = "Group config",
            description = "Enter the group details you created on the website here.",
            position = 0)
    String GROUP_SECTION = "GroupSection";

    @ConfigSection(
            name = "Self hosted config",
            description = "Configure your connection to a self hosted server.",
            position = 1,
            closedByDefault = true)
    String CONNECTION_SECTION = "ConnectionSection";

    @ConfigItem(
            keyName = "hideSidebar",
            name = "Hide sidebar",
            description = "Hide the GIM Hub panel from the RuneLite sidebar.")
    default boolean hideSidebar() {
        return false;
    }

    @ConfigItem(
            keyName = "groupName",
            name = "Group name (on the website)",
            description = "This is the group name you provided on the website when creating your group.",
            section = GROUP_SECTION)
    default String groupName() {
        return "";
    }

    @ConfigItem(
            keyName = "groupToken",
            name = "Group token",
            description =
                    "Secret token for your group provided by the website. Get this from the member which created the group on the site, or create a new one by visiting the site.",
            secret = true,
            section = GROUP_SECTION)
    default String authorizationToken() {
        return "";
    }

    @ConfigItem(
            keyName = "allowLiveViewing",
            name = "Allow live viewing",
            description =
                    "With a delay of 15 seconds, anyone with your group token can see your health, prayer, inventory, and game scene, including nearby players’ movement and equipment. Only group members have name labels.",
            section = GROUP_SECTION)
    default boolean allowLiveViewing() {
        return true;
    }

    @ConfigItem(
            keyName = "baseUrlOverride",
            name = "Server base URL override (leave blank to use public server)",
            description =
                    "Overrides the public server URL used to send data. Only change this if you are hosting your own server.",
            section = CONNECTION_SECTION)
    default String baseUrlOverride() {
        return "";
    }
}
