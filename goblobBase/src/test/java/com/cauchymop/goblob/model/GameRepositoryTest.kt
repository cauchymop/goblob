package com.cauchymop.goblob.model

import com.cauchymop.goblob.lobby.LobbyClient
import com.cauchymop.goblob.proto.PlayGameData
import com.google.common.truth.Truth.assertThat
import dagger.Lazy
import net.yura.lobby.model.Game
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mock
import org.mockito.Mockito
import org.mockito.Mockito.*
import org.mockito.junit.MockitoJUnitRunner

@RunWith(MockitoJUnitRunner::class)
class GameRepositoryTest {

  @Mock
  private lateinit var analytics: Analytics
  @Mock
  private lateinit var gameRepositoryImplementationDelegate: GameRepositoryImplementationDelegate
  @Mock
  private lateinit var lobbyClient: LobbyClient

  private lateinit var gameCache: PlayGameData.GameList.Builder
  private val gameDatas = GameDatas()

  private lateinit var gameRepository: GameRepository


  @Before
  fun setUp() {
    gameCache = PlayGameData.GameList.newBuilder()

    gameRepository = object : GameRepository(analytics = analytics,
        playerOneDefaultName = Lazy { "Pipo" },
        playerTwoDefaultName = "Bimbo",
        gameDatas = gameDatas,
        gameCache = gameCache),
        GameRepositoryImplementationDelegate by gameRepositoryImplementationDelegate {
      override fun getLobbyClient(): LobbyClient {
        return lobbyClient
      }

      override fun onAddOrUpdateLobbyGame(game: Game) {
        lobbyGamesById[game.id] = game
      }
    }
  }

  @After
  fun tearDown() {
    verify(gameRepositoryImplementationDelegate, atLeast(0)).log(safeAnyString())
    verifyNoMoreInteractions(analytics, gameRepositoryImplementationDelegate)
    verifyNoMoreInteractions(lobbyClient)
  }

  @Test
  fun commitGameChanges_localGame() {
    val black = gameDatas.createGamePlayer("pipo", "player1", true)
    val white = gameDatas.createGamePlayer("bimbo", "player2", true)
    val localGame = gameDatas.createNewGameData("pizza", PlayGameData.GameType.LOCAL, black, white)
    assertThat(gameCache.gamesMap.get("pizza")).isNull()

    gameRepository.commitGameChanges(localGame)

    assertThat(gameCache.gamesMap.get("pizza")).isEqualTo(localGame)
    verify(gameRepositoryImplementationDelegate).forceCacheRefresh()
  }

  @Test
  fun createNewLocalGame_andSelectGame_worksEndToEnd() {
    val selectionListener = mock(GameSelectionListener::class.java)
    gameRepository.addGameSelectionListener(selectionListener)

    val localGame = gameRepository.createNewLocalGame()

    assertThat(localGame.matchId).isEqualTo("local")
    assertThat(localGame.gameConfiguration.gameType).isEqualTo(PlayGameData.GameType.LOCAL)
    assertThat(localGame.gameConfiguration.black.isLocal).isTrue()
    assertThat(localGame.gameConfiguration.white.isLocal).isTrue()
    assertThat(localGame.gameConfiguration.black.id).isNotEmpty()
    assertThat(localGame.gameConfiguration.white.id).isNotEmpty()
    assertThat(gameCache.gamesMap.get("local")).isNotNull()
    verify(analytics).gameCreated(localGame)
    verify(gameRepositoryImplementationDelegate, atLeastOnce()).forceCacheRefresh()

    gameRepository.selectGame("local")
    verify(selectionListener).gameSelected(localGame)
    assertThat(gameRepository.currentMatchId).isEqualTo("local")
  }

  @Test
  fun commitGameChanges_remoteGameNotLocalTurn() {
    val black = gameDatas.createGamePlayer("pipo", "player1", true)
    val white = gameDatas.createGamePlayer("bimbo", "player2", false)
    val remoteGame = gameDatas.createNewGameData("123", PlayGameData.GameType.REMOTE, black, white).toBuilder().setTurn(PlayGameData.Color.WHITE).build()
    assertThat(gameCache.gamesMap.get("123")).isNull()

    gameRepository.commitGameChanges(remoteGame)

    assertThat(gameCache.gamesMap.get("123")).isEqualTo(remoteGame)
    verify(gameRepositoryImplementationDelegate).forceCacheRefresh()
    // Verify interaction with LobbyClient
    verify(lobbyClient).sendGameMessage(eq(123), safeEq(remoteGame.toByteArray()))
  }

  @Test
  fun commitGameChanges_remoteGameIsLocalTurn() {
    val black = gameDatas.createGamePlayer("pipo", "player1", true)
    val white = gameDatas.createGamePlayer("bimbo", "player2", false)
    val remoteGame = gameDatas.createNewGameData("123", PlayGameData.GameType.REMOTE, black, white)
    assertThat(gameCache.gamesMap.get("123")).isNull()

    gameRepository.commitGameChanges(remoteGame)

    // Verify it was caches but NOT published
    assertThat(gameCache.gamesMap.get("123")).isEqualTo(remoteGame)
    verify(gameRepositoryImplementationDelegate).forceCacheRefresh()
  }

  @Test
  fun leaveGame_callsLobbyClient_removesFromCache_andNotifiesListeners() {
    val black = gameDatas.createGamePlayer("pipo", "player1", true)
    val white = gameDatas.createGamePlayer("bimbo", "player2", false)
    val game = gameDatas.createNewGameData("123", PlayGameData.GameType.REMOTE, black, white)
    gameCache.putGames("123", game)

    val gameListListener = mock(GameListListener::class.java)
    gameRepository.addGameListListener(gameListListener)
    reset(gameListListener)

    gameRepository.leaveGame("123")

    verify(lobbyClient).leaveGame(123)
    assertThat(gameCache.gamesMap.get("123")).isNull()
    verify(gameRepositoryImplementationDelegate).forceCacheRefresh()
    verify(gameListListener).gameListChanged()
  }

  @Test
  fun onRemoveLobbyGame_removesFromCache_andNotifiesListeners() {
    val black = gameDatas.createGamePlayer("pipo", "player1", true)
    val white = gameDatas.createGamePlayer("bimbo", "player2", false)
    val game = gameDatas.createNewGameData("123", PlayGameData.GameType.REMOTE, black, white)
    gameCache.putGames("123", game)

    val gameListListener = mock(GameListListener::class.java)
    gameRepository.addGameListListener(gameListListener)
    reset(gameListListener)

    gameRepository.onRemoveLobbyGame(123)

    assertThat(gameCache.gamesMap.get("123")).isNull()
    verify(gameRepositoryImplementationDelegate).forceCacheRefresh()
    verify(gameListListener).gameListChanged()
  }

  @Test
  fun toNewGameData_alwaysPopulatesWhitePlayerWithValidId() {
    val game = Game("test", "", 2, 0).apply {
      id = 123
      players = setOf(net.yura.lobby.model.Player("Alice", 1), net.yura.lobby.model.Player("Bob", 1))
    }
    `when`(lobbyClient.myPlayerName()).thenReturn("Alice")

    val gameData = game.toNewGameData(gameDatas, lobbyClient)

    verify(lobbyClient).myPlayerName()
    assertThat(gameData.gameConfiguration.hasBlack()).isTrue()
    assertThat(gameData.gameConfiguration.hasWhite()).isTrue()
    assertThat(gameData.gameConfiguration.white.id).isNotEmpty()
    assertThat(gameData.gameConfiguration.black.id).isNotEmpty()
  }

  @Test
  fun firstPlayerName_prefersWhosTurnThenDeterministicSort() {
    val game = Game("test", "", 2, 0).apply {
      players = setOf(net.yura.lobby.model.Player("Zach", 1), net.yura.lobby.model.Player("Alice", 1))
    }
    assertThat(game.firstPlayerName()).isEqualTo("Alice")

    game.whosTurn = "Zach"
    assertThat(game.firstPlayerName()).isEqualTo("Zach")
  }

  @Test
  fun selectGame_stateCanLeave_doesNotCacheIncompleteGameData() {
    val game = Game("Alice's new Game", "", 2, 0).apply {
      id = 456
      players = setOf(net.yura.lobby.model.Player("Alice", 1))
    }
    `when`(lobbyClient.myPlayerName()).thenReturn("Alice")
    val selectionListener = mock(GameSelectionListener::class.java)
    gameRepository.addGameSelectionListener(selectionListener)

    gameRepository.onAddOrUpdateLobbyGame(game)
    gameRepository.selectGame("456")

    verify(lobbyClient).myPlayerName()
    assertThat(gameCache.gamesMap.get("456")).isNull()
    verify(selectionListener).gameSelectionPending("456")
  }

  private fun safeAnyString(): String {
    Mockito.anyString()
    return ""
  }

  private fun <T> safeEq(value: T): T {
    Mockito.eq(value)
    return value
  }
}


interface GameRepositoryImplementationDelegate {
  fun forceCacheRefresh()
  fun log(message: String)
}
