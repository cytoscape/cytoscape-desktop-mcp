# Changelog

All notable changes to this project will be documented in this file.

The format is based on [Keep a Changelog](https://keepachangelog.com/en/1.0.0/),
and this project adheres to [Semantic Versioning](https://semver.org/spec/v2.0.0.html).

## [1.1.1] - Unreleased

- Updated the bundled libraries: MCP SDK 1.1.5, Jackson 2.21.10, commonmark 0.33.0, Apache POI 5.5.1 and Lucene 10.6.1. POI and Lucene are the versions that Cytoscape 3.11 uses.
- The new MCP SDK can end sessions that are idle for 30 minutes. This is turned off, so sessions last as long as before.

## [1.1.0] - Unreleased

- Ported to Cytoscape 3.11, which this version requires. The app now builds with Java 25 against Jakarta REST and Jakarta Servlet. The last version for Cytoscape 3.10 is 1.0.3. [issues/25](https://github.com/cytoscape/cytoscape-desktop-mcp/issues/25)
- The `/mcp` endpoint is now served by the MCP SDK's own servlet, which replaces a copy of the SDK's code.
- Added `GET /mcp`, which opens an event stream for server notifications as the MCP standard describes. Earlier versions refused it.
- Fixed `command_gateway_invoke` rejecting every parameter of a command that lists none, such as `string protein query` right after stringApp is installed. The parameters now go to the command, as they do through CyREST. [pull/26](https://github.com/cytoscape/cytoscape-desktop-mcp/pull/26)
- Fixed `command_gateway_invoke` failing when a parameter with a minimum and maximum, such as the `limit` of `string protein query`, was sent as a number.
- Fixed CSV and other delimited text files with quoted fields, such as those written by R's `write.csv`. The quotes became part of column names and values, so no row matched a node, and a file with the delimiter inside quotes was rejected. This applies to `get_file_columns`, `load_cytoscape_network_view` and `table_import_file`.
- Fixed `table_import_file` splitting pipe-delimited files into single characters.

## [1.0.3] - 2026-08-31

- Fixed the app suppressing Cytoscape's Starter Panel on startup: building the command index registered a temporary network that raced Cytoscape's one-time "is this session empty?" check, leaving `View > Show Starter Panel` permanently unresponsive. The index is now built lazily on the first `command_gateway_search` call rather than at startup, and no longer refreshes during shutdown. [pull/19](https://github.com/cytoscape/cytoscape-desktop-mcp/pull/19)

## [mcpb-v1.0.3] - 2026-08-06

- Added support for releasing and publishing the MCP bridge (MCPB) to the MCP Registry and npm, so the bridge can be picked up by agentic marketplaces and "Install Now" style wrappers. Release CI now builds the `cytoscape-mcp.mcpb` bundle, publishes `@cytoscape/cytoscape-desktop-mcp-bridge` to npm, and submits `registry/server.json` (with the resolved version, release tag, and bundle SHA-256) to the MCP Registry. [pull/14](https://github.com/cytoscape/cytoscape-desktop-mcp/pull/14)

## [1.0.2] - 2026-05-25

- Fix mcp app reload during restart of desktop to be consistent, it was susceptible to be skipped due to race conditions in osgi timing.
. [pull/8](https://github.com/cytoscape/cytoscape-desktop-mcp/pull/8)


## [1.0.1] - 2026-05-25

- Fixed app init after installing app into a running instance of desktop. The app init routine wasn't getting triggered to render the toolbar icon for mcp and start the etl service, had to restart desktop. This fixes the behavior to force app init to run after install on current desktop. [pull/6](https://github.com/cytoscape/cytoscape-desktop-mcp/pull/6)

## [1.0.0] - 2026-05-25

First GA release.

-  Added TableImportFile mcp tool, [pull/5](https://github.com/cytoscape/cytoscape-desktop-mcp/pull/5)

## [1.0.0-rc.4] - 2026-04-25

-  Add 3 new tools for using desktop commands from llm: CommandGatewayGetTool, CommandGatewayInvokeTool, CommandGatewaySearchTool, [pull/3](https://github.com/cytoscape/cytoscape-desktop-mcp/pull/3)

## [1.0.0-rc.3] - 2026-03-25

### Added
- Claude Desktop extension bundle (`cytoscape-mcp.mcpb`) added to enable stdio bridge configuration to Cytoscape's MCP HTTP server, use `make build_claude_mcpb`
- 10 new tools added for visual style mapping and data column interrogation: `get_mappable_properties`, `get_compatible_columns`, `get_styles`, `switch_current_style`, `get_column_range`, `get_column_distinct_values`, `create_continuous_mapping`, `create_discrete_mapping`, `create_discrete_mapping_generated`, `create_passthrough_mapping`
- refer to [MCPManifest.md](./MCPManifest.md) for detailed descriptions of each MCP tool.

### Fixed / Changed
- `load_cytoscape_network_view` refactored from optional parameters to a ConditionalParameter model for improved LLM input guidance and more reliable parameter resolution
- Fixed conditional parameter processing on `load_cytoscape_network_view` to correctly handle waived vs. provided states
- Added inferred data types on tabular file column inspection and enforced a maximum-size cap on column value retrievals
- Revised tool descriptions across the manifest to remove direct tool-name self-references for cleaner LLM context
- Discrete mapping generator color input made conditional; node size is now locked when a size-based style mapping is applied
- Fixed stdio bridge timeout in the Claude Desktop extension
- Updated to mcp sdk 1.1.0, updated McpTransportProvider to follow the latest from 1.1.0.

- prompt activation examples
  - discrete mapping
    - `> map edge shape to interaction`
    - `> map weight to node size`
    - `> generate green colors on edges based on discrete values of confidence`
  - continous mapping
    - `> set color gradient on nodes from blue to red based on eccentricity`
  - pass through mapping
    - `> set node label to gene1`
  - manage styles
    - `> switch network style`
    - `> switch network style to default`  


---

## [1.0.0-rc.2] - 2026-03-11

### Added
- 2 new tools added for reading and updating properties of network default style: `set_visual_default`, `get_visual_style_defaults`
- refer to [MCPManifest.md](./MCPManifest.md) for detailed descriptions of each MCP tool.
-  prompt activation examples
  - `> increse the network edge width by 1` 
  - `> change the network node color to green`
  - `> change node label to courier new`
  - `> what properties can I lock on network`
  - `> lock node width and height on network`
  


## [1.0.0-rc.1] - 2026-03-09

### Added
- Initial release of the Cytoscape MCP Server app
- Embedded MCP (Model Context Protocol) server running inside Cytoscape Desktop CyRest HTTP (Streamable HTTP transport) — no separate server process required
- 9 MCP tools initially added related to loading and analyzing a network on desktop: `get_loaded_network_views`, `set_current_network_view`, `create_network_view`, `load_cytoscape_network_view`, `inspect_tabular_file`, `get_file_columns`, `analyze_network`, `get_layout_algorithms`, `apply_layout`
- refer to [MCPManifest.md](./MCPManifest.md) for detailed descriptions of each MCP tool.
-  prompt activation examples
  - `> open a network using cytoscape desktop` 
  - `> analyze the network`
  - `> change the network layout`

