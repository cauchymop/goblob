package com.cauchymop.goblob.lobby

import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.map
import net.yura.lobby.client.LobbyClient
import net.yura.lobby.client.LobbyCom
import net.yura.lobby.client.PushLobbyClient
import net.yura.lobby.model.Game
import net.yura.lobby.model.GameType
import net.yura.lobby.model.Player
import java.util.concurrent.ConcurrentHashMap

private const val PREFIX_LOGIN_ERROR = "login error:"
private const val PREFIX_SERVER_ERROR = "server error:"
private const val ERROR_ALREADY_IN_DB = "already in the database"

@OptIn(FlowPreview::class)
class LobbyClient(uuid: String, appName: String, version: String) : LobbyClient {

    private var myPlayerName: String = ""
    private val mycom: LobbyCom = LobbyCom(uuid, appName, version)
    private val listeners = mutableListOf<LobbyClientListener>()
    var gameType: GameType? = null
        private set

    val isConnected: Boolean
        get() = gameType != null && myPlayerName.isNotEmpty()

    private val games = ConcurrentHashMap<Int, Game>()
    private val _gamesFlow = MutableSharedFlow<Unit>(
        replay = 1,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    )

    val gamesFlow: Flow<List<Game>> = _gamesFlow
        .debounce(500)
        .map { games.values.toList() }

    init {
        mycom.addEventListener(this)
        mycom.connect("lobby.yura.net", 1964)
    }

    fun myPlayerName(): String = myPlayerName

    fun addListener(listener: LobbyClientListener) {
        listeners.add(listener)
    }

    fun removeListener(listener: LobbyClientListener) {
        listeners.remove(listener)
    }

    fun removeAllListeners() {
        listeners.clear()
    }

    fun createNewGame(name: String) {
        val game = Game(name, "", 2, Integer.MAX_VALUE)
        gameType?.let {
            game.type = gameType
        }
        println("OLIVIER: createNewGame $game with type: ${game.type}")
        mycom.createNewGame(game)
    }

    fun setGoogleLogin(email: String, idToken: String) {
        println("OLIVIER: setGoogleLogin(email:$email, idToken:$idToken)")
        mycom.setEmail(email)
        mycom.setOAuthToken("googleIdToken", idToken)
    }

    fun setNick(nick: String) {
        println("OLIVIER: setNick $nick")
        mycom.setNick(nick)
    }

    fun openGame(gameId: Int) {
        mycom.openGame(gameId)
    }

    fun closeGame(gameId: Int) {
        mycom.closeGame(gameId)
    }

    fun leaveGame(gameId: Int) {
        mycom.leaveGame(gameId)
    }

    fun joinGame(gameId: Int) {
        mycom.joinGame(gameId, null)
    }

    fun sendGameMessage(gameId: Int, message: ByteArray) {
        mycom.sendGameMessage(gameId, message)
    }

    fun sendPushToken(token: String) {
        println("OLIVIER: setPushToken $token, gameType: $gameType")
        if (gameType == null) return
        mycom.setPushToken(PushLobbyClient.PUSH_SYSTEM_FCM, gameType, token)
    }


    override fun connected() {
        println("OLIVIER: connected!")
        listeners.forEach { it.onConnected() }
        mycom.getGameTypes()
    }

    override fun disconnected() {
        println("OLIVIER: disconnected!")
    }

    override fun connecting(msg: String) {
        println("OLIVIER: connecting: $msg")
    }

    override fun error(msg: String) {
        // LobbyCom funnels both COMMAND_LOGIN_ERROR ("login error: ...") and
        // COMMAND_SERVER_ERROR ("server error: ...") into this single method.
        // We strip the prefix and route login errors and account collisions to onAuthError,
        // and general errors to onServerError.
        val trimmed = msg.trim()
        val lower = trimmed.lowercase()

        when {
            lower.startsWith(PREFIX_LOGIN_ERROR) -> {
                val detail = trimmed.substring(PREFIX_LOGIN_ERROR.length).trim()
                listeners.forEach { it.onAuthError(detail.ifEmpty { trimmed }) }
            }
            lower.startsWith(PREFIX_SERVER_ERROR) -> {
                val detail = trimmed.substring(PREFIX_SERVER_ERROR.length).trim()
                if (detail.contains(ERROR_ALREADY_IN_DB, ignoreCase = true)) {
                    listeners.forEach { it.onAuthError(detail) }
                } else {
                    listeners.forEach { it.onServerError(detail.ifEmpty { trimmed }) }
                }
            }
            else -> {
                if (lower.contains(ERROR_ALREADY_IN_DB)) {
                    listeners.forEach { it.onAuthError(trimmed) }
                } else {
                    listeners.forEach { it.onServerError(trimmed) }
                }
            }
        }
    }

    override fun ping(time: Long) {
        println("ping: $time")
    }

    override fun setUsername(userName: String, playerType: Int) {
        println("setUsername: " + userName)
        myPlayerName = userName
        listeners.forEach { it.onLoggedIn(userName) }
    }

    override fun addGameType(types: MutableList<Any?>) {
        val gameTypes = types.filterIsInstance<GameType>()
        println("addGameType: types = $gameTypes")
        gameType = gameTypes.first { it.name == "Go Blob" }
        listeners.forEach { it.onGameTypeReceived() }
        mycom.getGames(gameType)
    }

    override fun addOrUpdateGame(game: Game) {
        println("addOrUpdateGame $game")
        games[game.id] = game
        _gamesFlow.tryEmit(Unit)
        listeners.forEach {
            it.onAddOrUpdateLobbyGame(game)
        }
    }

    override fun removeGame(gameId: Int) {
        println("removeGame $gameId")
        games.remove(gameId)
        _gamesFlow.tryEmit(Unit)
    }

    override fun gameStarted(p0: Int) {
        println("gameStarted $p0")
    }

    override fun messageForGame(gameId: Int, gameData: Any?) {
        println("messageForGame gameId = $gameId gameData ${gameData?.javaClass?.simpleName}")
        val gameDataBytes: ByteArray? = when (gameData) {
            is ByteArray -> gameData
            else -> null
        }
        listeners.forEach {
            it.onLobbyGameDataChanged(gameId, gameDataBytes)
        }
    }

    override fun getClassLoader(p0: GameType?): ClassLoader {
        TODO("Not yet implemented")
    }

    override fun renamePlayer(p0: String?, p1: String?, p2: Int) {
        println("renamePlayer p0 = $p0 p1 = $p1, p2 = $p2")
    }

    override fun addPlayer(player: Player?) {
        println("addPlayer $player")
    }

    override fun addPlayer(playerId: Int, player: Player?) {
        println("addPlayer id = $playerId player = $player")
    }

    override fun removePlayer(p0: String?) {
        println("removePlayer $p0")
    }

    override fun removePlayer(id: Int, player: String?) {
        println("removePlayer id = $id player = $player")
    }

    override fun incomingChat(p0: String?, p1: String?) {
        println("incomingChat p0 = $p0 p1 = $p1")
    }

    override fun incomingChat(p0: Int, p1: String?, p2: String?) {
        println("incomingChat p0 = $p0 p1 = $p1, P2 = $p2")
    }

    override fun privateMessage(p0: String?, p1: String?) {
        println("privateMessage p0 = $p0 p1 = $p1")
    }

    override fun setUserInfo(p0: String, p1: MutableList<Any?>?) {
        println("setUserInfo p0 = $p0 p1 = $p1")
    }
}

interface LobbyClientListener {
    fun onAddOrUpdateLobbyGame(game: Game)
    fun onLobbyGameDataChanged(gameId: Int, gameDataBytes: ByteArray?)
    fun onGameTypeReceived() {}
    fun onConnected() {}
    fun onAuthError(message: String) {}
    fun onServerError(message: String) {}
    fun onLoggedIn(userName: String)
}
