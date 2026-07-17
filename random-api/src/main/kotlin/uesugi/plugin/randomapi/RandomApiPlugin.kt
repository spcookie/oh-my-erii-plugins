package uesugi.plugin.randomapi

import uesugi.spi.AgentPlugin
import uesugi.spi.PluginDefinition

@PluginDefinition(
    pluginId = "random-api",
    version = "1.0.0",
    description = "Configurable random/API command plugin"
)
class RandomApiPlugin : AgentPlugin()
