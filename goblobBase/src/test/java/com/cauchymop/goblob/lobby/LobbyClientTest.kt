package com.cauchymop.goblob.lobby

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import net.yura.lobby.model.Game
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class LobbyClientTest {

    @Test
    fun `gamesFlow debounces updates`() = runTest {
        val lobbyClient = LobbyClient("uuid", "app", "version")
        val games = mutableListOf<List<Game>>()

        val job = launch {
            lobbyClient.gamesFlow.collect {
                games.add(it)
            }
        }

        // Simulate receiving games quickly
        // Game constructor: public Game(String name, String options, int maxPlayers, long timeout)
        val game1 = Game("Game 1", "", 2, 1000)
        game1.id = 1
        lobbyClient.addOrUpdateGame(game1)

        val game2 = Game("Game 2", "", 2, 1000)
        game2.id = 2
        lobbyClient.addOrUpdateGame(game2)

        val game3 = Game("Game 3", "", 2, 1000)
        game3.id = 3
        lobbyClient.addOrUpdateGame(game3)

        // Wait less than debounce time
        delay(100)
        assertEquals(0, games.size) // Should not have emitted yet

        // Wait more than debounce time
        delay(600)
        assertEquals(1, games.size)
        assertEquals(3, games[0].size)

        // Simulate removal
        lobbyClient.removeGame(2)

        // Wait more than debounce time
        delay(600)
        assertEquals(2, games.size)
        assertEquals(2, games[1].size)
        assertEquals(1, games[1][0].id)
        assertEquals(3, games[1][1].id)

        job.cancel()
    }

    @Test
    fun `removeGame notifies listeners with gameId`() {
        val lobbyClient = LobbyClient("uuid", "app", "version")
        val removedGameIds = mutableListOf<Int>()

        lobbyClient.addListener(object : LobbyClientListener {
            override fun onAddOrUpdateLobbyGame(game: Game) {}
            override fun onRemoveLobbyGame(gameId: Int) { removedGameIds.add(gameId) }
            override fun onLobbyGameDataChanged(gameId: Int, gameDataBytes: ByteArray?) {}
            override fun onLoggedIn(userName: String) {}
        })

        lobbyClient.removeGame(42)

        assertEquals(listOf(42), removedGameIds)
    }

    @Test
    fun `error routes login error to onAuthError with prefix stripped`() {
        val lobbyClient = LobbyClient("uuid", "app", "version")
        val authErrors = mutableListOf<String>()
        val serverErrors = mutableListOf<String>()

        lobbyClient.addListener(object : LobbyClientListener {
            override fun onAddOrUpdateLobbyGame(game: Game) {}
            override fun onLobbyGameDataChanged(gameId: Int, gameDataBytes: ByteArray?) {}
            override fun onLoggedIn(userName: String) {}
            override fun onAuthError(message: String) { authErrors.add(message) }
            override fun onServerError(message: String) { serverErrors.add(message) }
        })

        lobbyClient.error("login error: Invalid credentials")

        assertEquals(listOf("Invalid credentials"), authErrors)
        assertEquals(emptyList<String>(), serverErrors)
    }

    @Test
    fun `error routes server error to onServerError with prefix stripped`() {
        val lobbyClient = LobbyClient("uuid", "app", "version")
        val authErrors = mutableListOf<String>()
        val serverErrors = mutableListOf<String>()

        lobbyClient.addListener(object : LobbyClientListener {
            override fun onAddOrUpdateLobbyGame(game: Game) {}
            override fun onLobbyGameDataChanged(gameId: Int, gameDataBytes: ByteArray?) {}
            override fun onLoggedIn(userName: String) {}
            override fun onAuthError(message: String) { authErrors.add(message) }
            override fun onServerError(message: String) { serverErrors.add(message) }
        })

        lobbyClient.error("server error: Invalid move")

        assertEquals(emptyList<String>(), authErrors)
        assertEquals(listOf("Invalid move"), serverErrors)
    }

    @Test
    fun `error routes login error containing already in the database to onAuthError`() {
        val lobbyClient = LobbyClient("uuid", "app", "version")
        val authErrors = mutableListOf<String>()
        val serverErrors = mutableListOf<String>()

        lobbyClient.addListener(object : LobbyClientListener {
            override fun onAddOrUpdateLobbyGame(game: Game) {}
            override fun onLobbyGameDataChanged(gameId: Int, gameDataBytes: ByteArray?) {}
            override fun onLoggedIn(userName: String) {}
            override fun onAuthError(message: String) { authErrors.add(message) }
            override fun onServerError(message: String) { serverErrors.add(message) }
        })

        lobbyClient.error("login error: user is already in the database")

        assertEquals(listOf("user is already in the database"), authErrors)
        assertEquals(emptyList<String>(), serverErrors)
    }

    @Test
    fun `error routes unexpected error format to onServerError`() {
        val lobbyClient = LobbyClient("uuid", "app", "version")
        val authErrors = mutableListOf<String>()
        val serverErrors = mutableListOf<String>()

        lobbyClient.addListener(object : LobbyClientListener {
            override fun onAddOrUpdateLobbyGame(game: Game) {}
            override fun onLobbyGameDataChanged(gameId: Int, gameDataBytes: ByteArray?) {}
            override fun onLoggedIn(userName: String) {}
            override fun onAuthError(message: String) { authErrors.add(message) }
            override fun onServerError(message: String) { serverErrors.add(message) }
        })

        lobbyClient.error("Connection dropped unexpectedly")

        assertEquals(emptyList<String>(), authErrors)
        assertEquals(listOf("Connection dropped unexpectedly"), serverErrors)
    }
}
