package io.github.footermandev.mmkb

import io.ktor.util.logging.debug
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import net.dv8tion.jda.api.EmbedBuilder
import net.dv8tion.jda.api.JDABuilder
import net.dv8tion.jda.api.entities.Activity
import net.dv8tion.jda.api.entities.Message
import net.dv8tion.jda.api.events.interaction.command.CommandAutoCompleteInteractionEvent
import net.dv8tion.jda.api.events.interaction.command.SlashCommandInteractionEvent
import net.dv8tion.jda.api.hooks.ListenerAdapter
import net.dv8tion.jda.api.interactions.InteractionContextType
import net.dv8tion.jda.api.interactions.commands.Command
import net.dv8tion.jda.api.interactions.commands.OptionType
import net.dv8tion.jda.api.interactions.commands.build.Commands
import net.dv8tion.jda.api.interactions.components.buttons.Button.link
import net.dv8tion.jda.api.requests.GatewayIntent
import net.dv8tion.jda.api.utils.cache.CacheFlag
import java.io.File
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.time.Instant
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.logging.ConsoleHandler
import java.util.logging.FileHandler
import java.util.logging.Level
import java.util.logging.LogRecord
import java.util.logging.Logger
import java.util.logging.SimpleFormatter

private val userCooldowns = ConcurrentHashMap<Long, Instant>()
private const val CooldownMinutes = 5L
private const val TargetUserId = 673740870427607070L

private val logger: Logger by lazy {
    val logger = Logger.getLogger("MMKBBot")
    logger.useParentHandlers = false

    val logDir = File(System.getProperty("user.home"), ".mmkbbot")
    if(!logDir.exists()) logDir.mkdirs()

    val fileHandler = FileHandler(
        File(logDir, "mmkbbot.log").absolutePath,
        10 * 1024 * 1024,
        5,
        true
    )

    fileHandler.formatter = object : SimpleFormatter() {
        override fun format(record: LogRecord): String {
            val timestamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"))
            return "[$timestamp] [${record.level}] ${record.message}\n"
        }
    }

    val consoleHandler = ConsoleHandler()
    consoleHandler.formatter = object : SimpleFormatter() {
        override fun format(record: LogRecord): String {
            val timestamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("HH:mm:ss"))
            return "[$timestamp] [${record.level}] ${record.message}\n"
        }
    }

    logger.addHandler(fileHandler)
    logger.addHandler(consoleHandler)
    logger.level = Level.INFO

    logger
}

suspend fun main() = coroutineScope {
    val token = System.getenv("BOT_TOKEN") ?: error("Discord Token not found")

    val treeUrl =
        "https://raw.githubusercontent.com/FooterManDev/Modded-Minecraft-Knowledge-Book/refs/heads/master/Writerside/1.tree"

    TopicIndex.perhapsReloadTree(treeUrl)
    Http.startPollingTree(treeUrl)

    val testUrl = TopicIndex.lookup("item-viewers", null)!!

    logger.info("Performing test...")
    logger.info("Looking up page 'item-viewers', result: $testUrl")
    logger.info("Fetching snippet for page: " + Http.fetchPageSnippet(testUrl, null))
    logger.info("Fetching snippet for page chapter 'rei': " + Http.fetchPageSnippet(testUrl, "rei"))
    logger.info("End test.")

    val jda = JDABuilder.createLight(
        token,
        GatewayIntent.DIRECT_MESSAGES,
        GatewayIntent.GUILD_EXPRESSIONS
    ).apply {
        disableCache(CacheFlag.MEMBER_OVERRIDES, CacheFlag.VOICE_STATE)
        enableCache(CacheFlag.EMOJI)
        setBulkDeleteSplittingEnabled(false)
        addEventListeners(interactionListener(treeUrl))
        setActivity(Activity.watching("Watching for commands and updates!"))
    }.build().awaitReady()

    jda.updateCommands().addCommands(
        Commands.slash("mmkb", "Lookup an MMKB Page").apply {
            addOption(OptionType.STRING, "page", "Topic Name (e.g. getting-started)", true, true)
            addOption(OptionType.STRING, "chapter", "Sub-section", false, true)
            setContexts(InteractionContextType.ALL)
        },
        Commands.slash("report", "Send issue report to MMKB author. Bot OR Documentation.").apply {
            addOption(OptionType.STRING, "content", "Content of issue.", true, false)
            setContexts(InteractionContextType.ALL)
        }
//        Commands.slash("search", "Lookup text from MMKB pages").apply {
//            addOption(OptionType.STRING, "query", "Text to search for", true)
//        }
    ).queue { logger.info("All commands registered.") }
}

fun interactionListener(treeUrl: String) = object : ListenerAdapter() {

    override fun onSlashCommandInteraction(e: SlashCommandInteractionEvent) {
        if (e.name == "mmkb") {

            runBlocking { TopicIndex.perhapsReloadTree(treeUrl) }

            val page = e.getOption("page")!!.asString
            val chapter = e.getOption("chapter")?.asString

            val baseUrl = TopicIndex.lookup(page, null)

            logger.info("MMKB command used by ${e.user.asTag} - page: $page, chapter: $chapter")
            logger.info("DEBUG: Fetching snippet for pageUrl=$baseUrl chapter=$chapter")

            if (baseUrl == null) {
                e.reply("❌ Topic **$page** not found.")
                    .setEphemeral(true)
                    .queue { sent -> sent.deleteOriginal().queueAfter(5, TimeUnit.SECONDS) }
                return
            }

            val snippet = runBlocking {
                Http.fetchPageSnippet(baseUrl, chapter)
            }

            val title = title(page)
            val chapterTitle = chapter?.let { TopicIndex.chapterTitleFor(page, it) }

            val link = if(chapter != null) {
                val frag = URLEncoder.encode(chapter, StandardCharsets.UTF_8.toString()).replace("+", "%20")
                "$baseUrl#$frag"
            } else baseUrl

            logger.info("Building Embed with contents: \n")
            logger.info(title + (chapterTitle?.let { " - $it" } ?: ""))
            logger.info("Title link: $link")
            logger.info(snippet)

            val emb = EmbedBuilder()
                .setTitle(title + (chapterTitle?.let { " - $it" } ?: ""), link)
                .setDescription(snippet.ifBlank { "*(no summary available)*" })
                .build()

            e.replyEmbeds(emb)
                .setAllowedMentions(emptyList<Message.MentionType>())
                .queue()
        }

        if(e.name == "report") {
            val uid = e.user.idLong
            val now = Instant.now()

            val lastUsage = userCooldowns[uid]
            if(lastUsage != null) {
                val timeSinceLastUse = ChronoUnit.MINUTES.between(lastUsage, now)
                if(timeSinceLastUse < CooldownMinutes) {
                    val remainingTime = CooldownMinutes - timeSinceLastUse
                    e.reply("Sending too many reports! Please wait $remainingTime minutes.")
                        .setEphemeral(true)
                        .queue()
                    return
                }
            }

            val messageContent = e.getOption("content")?.asString
            if (messageContent == null) {
                e.reply("❌ Please provide a message to send.")
                    .setEphemeral(true)
                    .queue()
                return
            }

            e.deferReply(true).queue()

            e.jda.retrieveUserById(TargetUserId).queue({ targetUser ->
                val embedBuilder = EmbedBuilder()
                    .setTitle("New Report")
                    .setDescription(messageContent)
                    .setColor(0x3498DB)
                    .setAuthor(
                        e.user.asTag,
                        null,
                        e.user.effectiveAvatarUrl
                    )
                    .setTimestamp(now)

                targetUser.openPrivateChannel().queue({ privateChannel ->
                    privateChannel.sendMessageEmbeds(embedBuilder.build()).queue(
                        { // Success
                            userCooldowns[uid] = now // Update cooldown only on success
                            logger.info("Successfully sent DM report to ${targetUser.asTag}")
                            e.hook.editOriginal("✅ Report sent successfully!")
                                .queue()
                        },
                        { error -> // Failure
                            logger.severe("Failed to send DM to ${targetUser.asTag}: ${error.message}")
                            e.hook.editOriginal("❌ Failed to send report. The recipient may have DMs disabled or have blocked the bot.")
                                .queue()
                        }
                    )
                }, { error ->
                    // Failed to open private channel
                    logger.severe("Failed to open private channel with target user: ${error.message}")
                    e.hook.editOriginal("❌ Cannot open private channel with target user.")
                        .queue()
                })
            }, { error ->
                // Failed to retrieve user
                logger.severe("Failed to retrieve target user: ${error.message}")
                e.hook.editOriginal("❌ Cannot find target user.")
                    .queue()
            })
        }

//        if(e.name == "search") {
//            val query = e.getOption("query")!!.asString
//            runBlocking {
//                val urls = SearchService.search(query)
//                if(urls.isEmpty()) { e.reply("No results for **$query**").setEphemeral(true).queue() }
//                else {
//                    val desc = urls.joinToString("\n") { "• <$it>" }
//                    val emb = EmbedBuilder()
//                        .setTitle("Results for '$query'")
//                        .setDescription(desc)
//                        .build()
//                    e.replyEmbeds(emb).queue()
//                }
//            }
//        }
    }

    override fun onCommandAutoCompleteInteraction(e: CommandAutoCompleteInteractionEvent) {
        if(e.name != "mmkb") return

        when(e.focusedOption.name) {
            "page" -> {
                val input   = e.focusedOption.value.lowercase()
                val choices = TopicIndex.currentKeys()
                    .filter { it.startsWith(input) }
                    .map { Command.Choice(it, it) }
                e.replyChoices(choices).queue()
            }
            "chapter" -> {
                val page    = e.options.find { it.name == "page" }?.asString?.lowercase()
                if(page == null) { e.replyChoices(emptyList()).queue(); return }
                val input   = e.focusedOption.value.lowercase()
                val choices = TopicIndex.chapterKeysFor(page)
                    .filter { it.startsWith(input) }
                    .take(25)
                    .map { Command.Choice(it, it) }
                e.replyChoices(choices).queue()
            }
        }
    }
}

private fun title(raw: String): String = raw.replace('-', ' ')
    .split(Regex("\\s+"))
    .joinToString(" ") { part ->
        if(part.isEmpty()) part else part.replaceFirstChar { c -> c.uppercaseChar() }
    }