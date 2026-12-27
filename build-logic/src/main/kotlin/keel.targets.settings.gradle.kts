import keel.games

games.map { it.controller }.distinct().forEach { include(":platform:$it") }
