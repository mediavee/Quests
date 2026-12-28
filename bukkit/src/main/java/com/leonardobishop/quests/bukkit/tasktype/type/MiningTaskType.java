package com.leonardobishop.quests.bukkit.tasktype.type;

import com.google.common.collect.HashBasedTable;
import com.google.common.collect.Table;
import com.leonardobishop.quests.bukkit.BukkitQuestsPlugin;
import com.leonardobishop.quests.bukkit.hook.coreprotect.AbstractCoreProtectHook;
import com.leonardobishop.quests.bukkit.hook.playerblocktracker.AbstractPlayerBlockTrackerHook;
import com.leonardobishop.quests.bukkit.item.QuestItem;
import com.leonardobishop.quests.bukkit.tasktype.BukkitTaskType;
import com.leonardobishop.quests.bukkit.util.TaskUtils;
import com.leonardobishop.quests.bukkit.util.constraint.TaskConstraintSet;
import com.leonardobishop.quests.common.player.QPlayer;
import com.leonardobishop.quests.common.player.questprogressfile.TaskProgress;
import com.leonardobishop.quests.common.quest.Quest;
import com.leonardobishop.quests.common.quest.Task;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.inventory.ItemStack;

import java.util.ArrayList;
import java.util.Collection;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

public final class MiningTaskType extends BukkitTaskType {

    private final BukkitQuestsPlugin plugin;
    private final Table<String, String, QuestItem> fixedQuestItemCache = HashBasedTable.create();
    private volatile BlockQuestIndex questIndex;

    private record BlockQuestIndex(
            int registeredCount,
            Map<Material, List<Quest>> questsByMaterial,
            List<Quest> wildcardQuests,
            Map<Material, List<Quest>> reverseQuestsByMaterial,
            List<Quest> reverseWildcardQuests,
            boolean hasReverseQuests
    ) { }

    public MiningTaskType(BukkitQuestsPlugin plugin) {
        super("blockbreak", TaskUtils.TASK_ATTRIBUTION_STRING, "Break a set amount of a block.", "blockbreakcertain");
        this.plugin = plugin;

        super.addConfigValidator(TaskUtils.useRequiredConfigValidator(this, "amount"));
        super.addConfigValidator(TaskUtils.useIntegerConfigValidator(this, "amount"));
        super.addConfigValidator(TaskUtils.useMaterialListConfigValidator(this, TaskUtils.MaterialListConfigValidatorMode.BLOCK, "block", "blocks"));
        super.addConfigValidator(TaskUtils.useItemStackConfigValidator(this, "item"));
        super.addConfigValidator(TaskUtils.useIntegerConfigValidator(this, "data"));
        super.addConfigValidator(TaskUtils.useBooleanConfigValidator(this, "check-playerblocktracker"));
        super.addConfigValidator(TaskUtils.useBooleanConfigValidator(this, "check-coreprotect"));
        super.addConfigValidator(TaskUtils.useIntegerConfigValidator(this, "check-coreprotect-time"));
        super.addConfigValidator(TaskUtils.useBooleanConfigValidator(this, "reverse-if-placed"));
        super.addConfigValidator(TaskUtils.useBooleanConfigValidator(this, "allow-negative-progress"));
        super.addConfigValidator(TaskUtils.useBooleanConfigValidator(this, "allow-silk-touch"));
    }

    @Override
    public void onReady() {
        fixedQuestItemCache.clear();
        this.questIndex = null;
        rebuildQuestIndexes();
    }

    private void rebuildQuestIndexes() {
        List<Quest> registered = getRegisteredQuests();
        Map<Quest, Set<Material>> allMatsPerQuest = new HashMap<>(registered.size());
        Set<Quest> allWildcardSet = new java.util.HashSet<>();
        Set<Material> seenAllMats = EnumSet.noneOf(Material.class);

        Map<Quest, Set<Material>> revMatsPerQuest = new HashMap<>();
        Set<Quest> revWildcardSet = new java.util.HashSet<>();
        Set<Material> seenRevMats = EnumSet.noneOf(Material.class);

        for (Quest quest : registered) {
            boolean wildcardAll = false;
            Set<Material> matsAll = EnumSet.noneOf(Material.class);
            boolean wildcardRev = false;
            Set<Material> matsRev = EnumSet.noneOf(Material.class);

            try {
                for (Task task : quest.getTasksOfType(getType())) {
                    boolean reverse = TaskUtils.getConfigBoolean(task, "reverse-if-placed");
                    List<String> checkBlocks = TaskUtils.getConfigStringList(
                            task, task.getConfigValues().containsKey("block") ? "block" : "blocks");

                    if (checkBlocks == null) {
                        wildcardAll = true;
                        if (reverse) {
                            wildcardRev = true;
                        }
                    } else if (!checkBlocks.isEmpty()) {
                        for (String materialName : checkBlocks) {
                            String[] parts = materialName.split(":", 2);
                            Material material = Material.getMaterial(parts[0]);
                            if (material != null) {
                                matsAll.add(material);
                                if (reverse) {
                                    matsRev.add(material);
                                }
                            }
                        }
                    }
                }
            } catch (RuntimeException ex) {
                // Isolate malformed task config (e.g. non-string/null YAML entries) so one bad quest never breaks the index
                wildcardAll = true;
                wildcardRev = true;
            }

            if (wildcardAll) {
                allWildcardSet.add(quest);
            } else if (!matsAll.isEmpty()) {
                allMatsPerQuest.put(quest, matsAll);
                seenAllMats.addAll(matsAll);
            }

            if (wildcardRev) {
                revWildcardSet.add(quest);
            } else if (!matsRev.isEmpty()) {
                revMatsPerQuest.put(quest, matsRev);
                seenRevMats.addAll(matsRev);
            }
        }

        List<Quest> newWildcard = new ArrayList<>();
        EnumMap<Material, List<Quest>> newByMat = new EnumMap<>(Material.class);
        for (Material mat : seenAllMats) {
            newByMat.put(mat, new ArrayList<>());
        }

        List<Quest> newRevWildcard = new ArrayList<>();
        EnumMap<Material, List<Quest>> newRevByMat = new EnumMap<>(Material.class);
        for (Material mat : seenRevMats) {
            newRevByMat.put(mat, new ArrayList<>());
        }

        // Preserve original registration order in every bucket
        for (Quest quest : registered) {
            if (allWildcardSet.contains(quest)) {
                newWildcard.add(quest);
                for (List<Quest> bucket : newByMat.values()) {
                    bucket.add(quest);
                }
            } else {
                Set<Material> mats = allMatsPerQuest.get(quest);
                if (mats != null) {
                    for (Material mat : mats) {
                        newByMat.get(mat).add(quest);
                    }
                }
            }

            if (revWildcardSet.contains(quest)) {
                newRevWildcard.add(quest);
                for (List<Quest> bucket : newRevByMat.values()) {
                    bucket.add(quest);
                }
            } else {
                Set<Material> mats = revMatsPerQuest.get(quest);
                if (mats != null) {
                    for (Material mat : mats) {
                        newRevByMat.get(mat).add(quest);
                    }
                }
            }
        }

        this.questIndex = new BlockQuestIndex(
                registered.size(),
                newByMat,
                List.copyOf(newWildcard),
                newRevByMat,
                List.copyOf(newRevWildcard),
                !newRevWildcard.isEmpty() || !newRevByMat.isEmpty()
        );
    }

    private Collection<Quest> getCandidateQuests(Material material) {
        BlockQuestIndex idx = this.questIndex;
        List<Quest> registered = getRegisteredQuests();
        if (idx == null || idx.registeredCount != registered.size()) {
            return registered;
        }
        return idx.questsByMaterial.getOrDefault(material, idx.wildcardQuests);
    }

    private Collection<Quest> getReverseCandidateQuests(Material material) {
        BlockQuestIndex idx = this.questIndex;
        List<Quest> registered = getRegisteredQuests();
        if (idx == null || idx.registeredCount != registered.size()) {
            return registered;
        }
        if (!idx.hasReverseQuests) {
            return List.of();
        }
        return idx.reverseQuestsByMaterial.getOrDefault(material, idx.reverseWildcardQuests);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBlockBreak(BlockBreakEvent event) {
        Player player = event.getPlayer();
        if (player.hasMetadata("NPC")) {
            return;
        }

        QPlayer qPlayer = plugin.getPlayerManager().getPlayer(player.getUniqueId());
        if (qPlayer == null) {
            return;
        }

        Block block = event.getBlock();
        Collection<Quest> candidates = getCandidateQuests(block.getType());
        if (candidates.isEmpty()) {
            return;
        }

        ItemStack item = plugin.getVersionSpecificHandler().getItemInMainHand(player);
        boolean silkTouchPresent = item != null && item.getEnchantmentLevel(Enchantment.SILK_TOUCH) > 0;

        for (TaskUtils.PendingTask pendingTask : TaskUtils.getApplicableTasks(player, qPlayer, this, candidates, TaskConstraintSet.ALL)) {
            Quest quest = pendingTask.quest();
            Task task = pendingTask.task();
            TaskProgress taskProgress = pendingTask.taskProgress();

            super.debug("Player mined block " + block.getType(), quest.getId(), task.getId(), player.getUniqueId());

            boolean allowSilkTouch = TaskUtils.getConfigBoolean(task, "allow-silk-touch", true);
            if (!allowSilkTouch && silkTouchPresent) {
                super.debug("allow-silk-touch is enabled, continuing...", quest.getId(), task.getId(), player.getUniqueId());
                continue;
            }

            super.debug("allow-silk-touch is disabled, checking block", quest.getId(), task.getId(), player.getUniqueId());

            if (!TaskUtils.matchBlock(this, pendingTask, block, player.getUniqueId())) {
                super.debug("Continuing...", quest.getId(), task.getId(), player.getUniqueId());
                continue;
            }

            if (task.hasConfigKey("item")) {
                if (item == null) {
                    super.debug("Specific item is required, player has no item in hand; continuing...", quest.getId(), task.getId(), player.getUniqueId());
                    continue;
                }

                super.debug("Specific item is required; player held item is of type '" + item.getType() + "'", quest.getId(), task.getId(), player.getUniqueId());

                QuestItem qi;
                if ((qi = fixedQuestItemCache.get(quest.getId(), task.getId())) == null) {
                    QuestItem fetchedItem = TaskUtils.getConfigQuestItem(task, "item", "data");
                    fixedQuestItemCache.put(quest.getId(), task.getId(), fetchedItem);
                    qi = fetchedItem;
                }

                boolean exactMatch = TaskUtils.getConfigBoolean(task, "exact-match", true);
                if (!qi.compareItemStack(item, exactMatch)) {
                    super.debug("Item does not match required item, continuing...", quest.getId(), task.getId(), player.getUniqueId());
                    continue;
                } else {
                    super.debug("Item matches required item", quest.getId(), task.getId(), player.getUniqueId());
                }
            }

            boolean playerBlockTrackerEnabled = TaskUtils.getConfigBoolean(task, "check-playerblocktracker");

            if (playerBlockTrackerEnabled) {
                AbstractPlayerBlockTrackerHook playerBlockTrackerHook = plugin.getPlayerBlockTrackerHook();
                if (playerBlockTrackerHook != null) {
                    super.debug("Running PlayerBlockTracker lookup", quest.getId(), task.getId(), player.getUniqueId());

                    boolean result = playerBlockTrackerHook.checkBlock(block);
                    if (result) {
                        super.debug("PlayerBlockTracker lookup indicates this is a player placed block, continuing...", quest.getId(), task.getId(), player.getUniqueId());
                        continue;
                    }

                    super.debug("PlayerBlockTracker lookup OK", quest.getId(), task.getId(), player.getUniqueId());
                } else {
                    super.debug("check-playerblocktracker is enabled, but PlayerBlockTracker is not detected on the server", quest.getId(), task.getId(), player.getUniqueId());
                    continue; // we want to prevent progressing in quest if PBT failed to start and was expected to
                }
            }

            Runnable increment = () -> {
                int progress = TaskUtils.incrementIntegerTaskProgress(taskProgress);
                super.debug("Incrementing task progress (now " + progress + ")", quest.getId(), task.getId(), player.getUniqueId());

                int amount = (int) task.getConfigValue("amount");
                if (progress >= amount) {
                    super.debug("Marking task as complete", quest.getId(), task.getId(), player.getUniqueId());
                    taskProgress.setCompleted(true);
                }

                TaskUtils.sendTrackAdvancement(player, quest, task, pendingTask, amount);
            };

            boolean coreProtectEnabled = TaskUtils.getConfigBoolean(task, "check-coreprotect");
            int coreProtectTime = (int) task.getConfigValue("check-coreprotect-time", 3600);

            if (coreProtectEnabled) {
                AbstractCoreProtectHook coreProtectHook = plugin.getCoreProtectHook();
                if (coreProtectHook != null) {
                    super.debug("Running CoreProtect lookup (may take a while)", quest.getId(), task.getId(), player.getUniqueId());

                    // Run CoreProtect lookup
                    plugin.getCoreProtectHook().checkBlock(block, coreProtectTime).thenAccept(result -> {
                        if (result) {
                            super.debug("CoreProtect lookup indicates this is a player placed block, continuing...", quest.getId(), task.getId(), player.getUniqueId());
                        } else {
                            super.debug("CoreProtect lookup OK", quest.getId(), task.getId(), player.getUniqueId());
                            increment.run();
                        }
                    }).exceptionally(throwable -> {
                        super.debug("CoreProtect lookup failed: " + throwable.getMessage(), quest.getId(), task.getId(), player.getUniqueId());
                        throwable.printStackTrace();
                        return null;
                    });

                    continue;
                }

                super.debug("check-coreprotect is enabled, but CoreProtect is not detected on the server", quest.getId(), task.getId(), player.getUniqueId());
                continue; // we want to prevent progressing in quest if CoreProtect failed to start and was expected to
            }

            increment.run();
        }
    }

    // subtract if enabled
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBlockPlace(BlockPlaceEvent event) {
        Block block = event.getBlock();
        Collection<Quest> candidates = getReverseCandidateQuests(block.getType());
        if (candidates.isEmpty()) {
            return;
        }

        Player player = event.getPlayer();
        if (player.hasMetadata("NPC")) {
            return;
        }

        QPlayer qPlayer = plugin.getPlayerManager().getPlayer(player.getUniqueId());
        if (qPlayer == null) {
            return;
        }

        for (TaskUtils.PendingTask pendingTask : TaskUtils.getApplicableTasks(player, qPlayer, this, candidates, TaskConstraintSet.ALL)) {
            Quest quest = pendingTask.quest();
            Task task = pendingTask.task();
            TaskProgress taskProgress = pendingTask.taskProgress();

            super.debug("Player placed block " + block.getType(), quest.getId(), task.getId(), player.getUniqueId());

            boolean reverseIfPlaced = TaskUtils.getConfigBoolean(task, "reverse-if-placed");
            if (!reverseIfPlaced) {
                continue;
            }

            super.debug("reverse-if-placed is enabled, checking block", quest.getId(), task.getId(), player.getUniqueId());

            if (!TaskUtils.matchBlock(this, pendingTask, block, player.getUniqueId())) {
                super.debug("Continuing...", quest.getId(), task.getId(), player.getUniqueId());
                continue;
            }

            boolean allowNegativeProgress = TaskUtils.getConfigBoolean(task, "allow-negative-progress", true);
            int currentProgress = TaskUtils.getIntegerTaskProgress(taskProgress);
            if (currentProgress <= 0 && !allowNegativeProgress) {
                super.debug("Task progress is already at zero and negative progress is disabled, skipping decrement", quest.getId(), task.getId(), player.getUniqueId());
                continue;
            }

            int progress = TaskUtils.decrementIntegerTaskProgress(taskProgress);
            super.debug("Decrementing task progress (now " + progress + ")", quest.getId(), task.getId(), player.getUniqueId());

            int amount = (int) task.getConfigValue("amount");
            TaskUtils.sendTrackAdvancement(player, quest, task, pendingTask, amount);
        }
    }
}
