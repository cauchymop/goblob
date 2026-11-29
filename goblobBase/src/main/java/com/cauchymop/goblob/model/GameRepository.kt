package com.cauchymop.goblob.model

import com.cauchymop.goblob.lobby.LobbyClient
import com.cauchymop.goblob.lobby.LobbyClientListener
import com.cauchymop.goblob.lobby.isJoinable
import com.cauchymop.goblob.lobby.isMyGame
import com.cauchymop.goblob.proto.PlayGameData
import com.cauchymop.goblob.proto.PlayGameData.GameData
import com.google.common.collect.Lists
import dagger.Lazy
import net.yura.lobby.model.Game
import javax.inject.Named

const val NO_MATCH_ID = "No Selected MatchId"

private const val LOCAL_MATCH_ID = "local"
private const val PLAYER_ONE_ID = "player1"
private const val PLAYER_TWO_ID = "player2"

abstract class GameRepository(
    protected var analytics: Analytics,
    @param:Named("PlayerOneDefaultName") private val playerOneDefaultName: Lazy<String>,
    @param:Named("PlayerTwoDefaultName") private val playerTwoDefaultName: String,
    val gameDatas: GameDatas,
    protected val gameCache: PlayGameData.GameList.Builder
) : LobbyClientListener {

    var currentMatchId: String = NO_MATCH_ID
        private set
    var pendingMatchId: String? = null
    private var openedLobbyGameId: Int? = null

    protected val gameListlisteners = Lists.newArrayList<GameListListener>()
    private val gameChangelisteners = Lists.newArrayList<GameChangeListener>()
    private val gameSelectionListeners = Lists.newArrayList<GameSelectionListener>()

    protected val lobbyGamesById: MutableMap<Int, Game> = mutableMapOf()

    val lobbyGames: Iterable<Game>
        get() = lobbyGamesById.values
            .filter { !gameCache.containsGames(it.id.toString()) }
            .sortedBy { it.numOfPlayers }

    val myTurnGames: Iterable<GameData>
        get() = gameCache.gamesMap.values.filter(gameDatas::isLocalTurn)

    val theirTurnGames: Iterable<GameData>
        get() = gameCache.gamesMap.values.filterNot(gameDatas::isLocalTurn)


    val currentGame: GameData?
        get() = gameCache.gamesMap[currentMatchId]

    fun commitGameChanges(gameData: GameData) {
        saveToCache(gameData)
        if (gameDatas.isRemoteGame(gameData)) {
            val isLocalTurn = gameDatas.isLocalTurn(gameData)
            log("commitGameChanges: isLocalTurn=$isLocalTurn, phase=${gameData.phase}, turn=${gameData.turn}")
            // In Yura Lobby, sending a message automatically passes the server-side turn.
            // Therefore, we must ONLY publish the game state if it is no longer our local turn.
            // This ensures that if we accept a configuration but it is still our turn locally
            // (due to a handicap), we don't accidentally forfeit our turn in the Lobby.
            val shouldPublish = !isLocalTurn
            if (shouldPublish) {
                publishRemoteGameState(gameData)
            } else {
                log("Not publishing game state to remote server: local turn is true")
            }
        }
        forceCacheRefresh()
    }
    protected abstract fun forceCacheRefresh()

    abstract fun getLobbyClient(): LobbyClient

    protected fun saveToCache(gameData: GameData, forceOverwrite: Boolean = false): Boolean {
        log("saveToCache " + gameData.matchId)
        val existingGame = gameCache.gamesMap[gameData.matchId]
        log(" -> existingGame found = " + (existingGame != null))
        val changed = forceOverwrite || existingGame == null || gameData.sequenceNumber > existingGame.sequenceNumber
        if (changed) {
            gameCache.putGames(gameData.matchId, gameData)
            fireGameChanged(gameData)
        } else {
            log("Ignoring GameData with an old or same sequence number (${gameData.sequenceNumber} when existing is ${existingGame.sequenceNumber})")
        }
        return changed
    }

//    fun publishUnpublishedGames() {
//        for (matchId in ImmutableSet.copyOf(gameCache.unpublishedMap.keys)) {
//            val gameData = gameCache.gamesMap[matchId]
//            // The match can be absent if the user changed.
//            if (gameData != null && publishRemoteGameState(gameData)) {
//                gameCache.removeUnpublished(gameData.matchId)
//            }
//        }
//    }

    protected fun publishRemoteGameState(gameData: GameData): Boolean {
        log("publishRemoteGameState: $gameData")
//            val playerId = gameDatas.getCurrentPlayer(gameData).id
        val gameDataBytes = gameData.toByteArray()
        getLobbyClient().sendGameMessage(gameData.matchId.toInt(), gameDataBytes)
//            log(Log.DEBUG, TAG, "takeTurn $turnParticipantId")
//            val turnBasedClient = turnBasedClientProvider.get()
//            turnBasedClient.takeTurn(gameData.matchId, gameDataBytes, turnParticipantId)
//            if (gameData.phase == Phase.FINISHED) {
//                turnBasedClient.finishMatch(gameData.matchId)
//                fireGameSelected(gameData)
//            }
        return true
//        } else {
//            gameCache.putUnpublished(gameData.matchId, IGNORED_VALUE)
//            return false
//        }
    }

    protected fun removeFromCache(matchId: String) {
        log("removeFromCache $matchId")
        gameCache.removeGames(matchId)
        forceCacheRefresh()
    }

    fun clearCache() {
        log("clearCache")
        lobbyGamesById.clear()
        closeCurrentLobbyGame()
        gameCache.clearGames()
        forceCacheRefresh()
        selectGame(NO_MATCH_ID)
        fireGameListChanged()
    }

    private fun openLobbyGame(gameId: Int) {
        if (openedLobbyGameId == gameId) {
            return
        }
        val game = lobbyGamesById[gameId]
        val myPlayerName = getLobbyClient().myPlayerName()
        if (game != null) {
            val state = game.getState(myPlayerName)
            if (state != Game.STATE_CAN_PLAY && state != Game.STATE_CAN_WATCH) {
                log("openLobbyGame: game $gameId is not running yet (state=$state), skipping openGame")
                return
            }
        }
        closeCurrentLobbyGame()
        openedLobbyGameId = gameId
        getLobbyClient().openGame(gameId)
    }

    private fun closeCurrentLobbyGame() {
        openedLobbyGameId?.let {
            getLobbyClient().closeGame(it)
            openedLobbyGameId = null
        }
    }

    fun leaveGame(matchId: String) {
        log("leaveGame $matchId")
        val lobbyGameId = matchId.toIntOrNull()
        lobbyGameId?.let {
            getLobbyClient().leaveGame(it)
            lobbyGamesById.remove(it)
        }
        closeCurrentLobbyGame()
        removeFromCache(matchId)
        selectGame(NO_MATCH_ID)
        fireGameListChanged()
    }

    fun selectGame(matchId: String) {
        log("selectGame matchId = $matchId")
        val targetLobbyGameId = matchId.toIntOrNull()
        if (currentMatchId == matchId && (targetLobbyGameId == null || openedLobbyGameId == targetLobbyGameId)) {
            return
        }

        if (currentMatchId != matchId) {
            closeCurrentLobbyGame()
        }

        if (matchId == NO_MATCH_ID) {
            currentMatchId = NO_MATCH_ID
            fireGameSelected(null)
            return
        }

        if (!gameCache.containsGames(matchId)) {
            pendingMatchId = matchId
            targetLobbyGameId?.let { lobbyGameId ->
                val game = lobbyGamesById[lobbyGameId] ?: return@let
                val myPlayerName = getLobbyClient().myPlayerName()
                when (game.getState(myPlayerName)) {
                    Game.STATE_CAN_PLAY -> openLobbyGame(lobbyGameId)
                    Game.STATE_CAN_LEAVE -> {
                        // Game is waiting for an opponent. Do not convert or cache incomplete GameData.
                    }
                    Game.STATE_CAN_JOIN -> getLobbyClient().joinGame(lobbyGameId)
                }
            }
            fireGameSelectionPending(matchId)
            return
        }

        currentMatchId = matchId

        // If it's a lobby game, we need to call openGame to receive updates (even if it's already in cache)
        targetLobbyGameId?.let { lobbyGameId ->
            if (lobbyGamesById.containsKey(lobbyGameId)) {
                openLobbyGame(lobbyGameId)
            }
        }

        fireGameSelected(gameCache.gamesMap[matchId])
    }

    fun addGameListListener(listener: GameListListener) {
        gameListlisteners.add(listener)
        listener.gameListChanged()
    }

    fun removeGameListListener(listener: GameListListener) {
        gameListlisteners.remove(listener)
    }

    fun addGameChangeListener(listener: GameChangeListener) {
        gameChangelisteners.add(listener)
    }

    fun removeGameChangeListener(listener: GameChangeListener) {
        gameChangelisteners.remove(listener)
    }

    fun addGameSelectionListener(listener: GameSelectionListener) {
        gameSelectionListeners.add(listener)
        listener.gameSelected(currentGame)
    }

    fun removeGameSelectionListener(listener: GameSelectionListener) {
        gameSelectionListeners.remove(listener)
    }

    protected fun fireGameListChanged() {
        for (listener in gameListlisteners) {
            listener.gameListChanged()
        }
    }

    private fun fireGameChanged(gameData: GameData) {
        for (listener in gameChangelisteners) {
            listener.gameChanged(gameData)
        }
    }

    protected fun fireGameSelected(gameData: GameData?) {
        for (listener in gameSelectionListeners) {
            listener.gameSelected(gameData)
        }
    }

    protected fun fireGameSelectionPending(matchId: String) {
        for (listener in gameSelectionListeners) {
            listener.gameSelectionPending(matchId)
        }
    }

    protected abstract fun log(message: String)

    fun createNewLocalGame(): GameData {
        val black = gameDatas.createGamePlayer(PLAYER_ONE_ID, playerOneDefaultName.get(), true)
        val white = gameDatas.createGamePlayer(PLAYER_TWO_ID, playerTwoDefaultName, true)
        removeFromCache(LOCAL_MATCH_ID)
        val localGame =
            gameDatas.createNewGameData(LOCAL_MATCH_ID, PlayGameData.GameType.LOCAL, black, white)
        analytics.gameCreated(localGame)
        commitGameChanges(localGame)
        return localGame
    }

    private var waitingForCreatedGame = false

    fun createNewRemoteGame(): Boolean {
        if (!getLobbyClient().isConnected) {
            log("Error: Lobby is not connected, cannot create remote game.")
            return false
        }
        val userName = getLobbyClient().myPlayerName()
        waitingForCreatedGame = true
        getLobbyClient().createNewGame("$userName's new Game")
        return true
    }

    override fun onAddOrUpdateLobbyGame(game: Game) {
        log("onAddOrUpdateLobbyGame: ${game.id}")
        // Filter out games that I can't join or I am not a participant of.
        val myPlayerName = getLobbyClient().myPlayerName()
        if (!game.isJoinable(myPlayerName) && !game.isMyGame(myPlayerName)) {
            val removed = lobbyGamesById.remove(game.id) != null
            if (removed) {
                removeFromCache(game.id.toString())
                if (currentMatchId == game.id.toString()) {
                    closeCurrentLobbyGame()
                    selectGame(NO_MATCH_ID)
                }
                fireGameListChanged()
            }
            return
        }

        lobbyGamesById[game.id] = game
        fireGameListChanged()

        // When a newly created game is confirmed by the lobby, select it
        if (waitingForCreatedGame && game.isMyGame(myPlayerName)) {
            waitingForCreatedGame = false
            selectGame(game.id.toString())
            return
        }

        // If this game was pending selection or is currently active and just became ready to play, select it
        val isReadyToPlay = game.getState(myPlayerName) == Game.STATE_CAN_PLAY
        val isCurrentOrPending = currentMatchId == game.id.toString() || pendingMatchId == game.id.toString()
        if (isReadyToPlay && isCurrentOrPending && openedLobbyGameId != game.id) {
            selectGame(game.id.toString())
        }
    }

    override fun onRemoveLobbyGame(gameId: Int) {
        log("onRemoveLobbyGame: $gameId")
        lobbyGamesById.remove(gameId)
        removeFromCache(gameId.toString())
        if (currentMatchId == gameId.toString()) {
            closeCurrentLobbyGame()
            selectGame(NO_MATCH_ID)
        }
        fireGameListChanged()
    }

    override fun onLobbyGameDataChanged(gameId: Int, gameDataBytes: ByteArray?) {
        log("onLobbyGameDataChanged $gameId")
        val game = lobbyGamesById[gameId] ?: return

        var gameData: GameData? = null
        if (gameDataBytes != null && gameDataBytes.isNotEmpty()) {
            val parsed = GameData.parseFrom(gameDataBytes)
            gameData = fillLocalStates(parsed.toBuilder()).build()
        } else if (game.players.size >= 2 && game.firstPlayerName() == getLobbyClient().myPlayerName()) {
            gameData = game.toNewGameData(gameDatas, getLobbyClient())
        }

        if (gameData != null) {
            saveToCache(gameData, forceOverwrite = true)
            forceCacheRefresh()
            if (pendingMatchId == game.id.toString()) {
                pendingMatchId = null
                selectGame(gameData.matchId)
            }
        }
    }

    override fun onLoggedIn(userName: String) {
        log("onLoggedIn: $userName")
        // When we log in, we need to refresh the local states of all cached games
        // to ensure the isLocal fields are correctly set for the new user.
        var changed = false
        gameCache.gamesMap.forEach { (matchId, gameData) ->
            if (gameDatas.isRemoteGame(gameData)) {
                val updatedGameData = fillLocalStates(gameData.toBuilder()).build()
                if (updatedGameData != gameData) {
                    gameCache.putGames(matchId, updatedGameData)
                    changed = true
                }
            }
        }
        if (changed) {
            forceCacheRefresh()
            fireGameListChanged()
        }
        gameListlisteners.forEach { it.onLoginSuccess(userName) }
    }

    override fun onServerError(message: String) {
        log("Server error received: $message")
        // Don't auto-reopen on server error to avoid infinite loops when the server rejects moves
        // If the state is broken, we keep it as is, or we could reset to the last known good state
        // if we had it. For now, we just pass the error to the UI.
        gameListlisteners.forEach { it.onServerError(message) }
    }

    private fun fillLocalStates(gameData: GameData.Builder): GameData.Builder {
        val myPlayerName = getLobbyClient().myPlayerName()
        val iAmBlack = gameData.gameConfiguration.black.id == myPlayerName

        val gameConfiguration = gameData.gameConfigurationBuilder
        val blackPlayer = gameConfiguration.blackBuilder
        val whitePlayer = gameConfiguration.whiteBuilder
        blackPlayer.isLocal = iAmBlack
        whitePlayer.isLocal = !iAmBlack

        if (!iAmBlack && whitePlayer.id.isEmpty()) {
            whitePlayer.id = myPlayerName
            whitePlayer.name = myPlayerName
        } else if (whitePlayer.id.isEmpty()) {
            whitePlayer.id = "opponent"
            whitePlayer.name = "opponent"
        }

        return gameData
    }

}

interface GameListListener {
    fun gameListChanged()
    fun onLoginSuccess(userName: String) {}
    fun onAuthError(message: String) {}
    fun onServerError(message: String) {}
}

interface GameChangeListener {
    fun gameChanged(gameData: GameData)
}

interface GameSelectionListener {
    fun gameSelected(gameData: GameData?)
    fun gameSelectionPending(matchId: String) {}
}

fun Game.firstPlayerName(): String? {
    return whosTurn ?: players.minOfOrNull { it.toString() }
}

fun Game.toNewGameData(gameDatas: GameDatas, lobbyClient: LobbyClient): GameData {
    val firstPlayer = firstPlayerName()
    val black: String? = firstPlayer
    val white = players.firstOrNull { it.toString() != black }?.toString() ?: ""
    val myPlayerName = lobbyClient.myPlayerName()
    val blackPlayer = black?.let { gameDatas.createGamePlayer(it, it, it == myPlayerName) }
    val whitePlayer = gameDatas.createGamePlayer(white, white, white == myPlayerName)
    return gameDatas.createNewGameData(
        id.toString(),
        PlayGameData.GameType.REMOTE,
        blackPlayer,
        whitePlayer,
    )
}
