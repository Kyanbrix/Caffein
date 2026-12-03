package com.github.kyanbrix.component;

import com.github.kyanbrix.component.slashcommand.CollectionChests;
import com.github.kyanbrix.component.slashcommand.ListenBrainz;
import com.github.kyanbrix.component.slashcommand.QuestView;
import com.github.kyanbrix.component.slashcommand.Shop;
import com.github.kyanbrix.component.slashcommand.Transcribe;
import net.dv8tion.jda.api.components.tree.MessageComponentTree;
import net.dv8tion.jda.api.entities.Guild;
import net.dv8tion.jda.api.entities.ISnowflake;
import net.dv8tion.jda.api.entities.Member;
import net.dv8tion.jda.api.entities.Role;
import net.dv8tion.jda.api.events.interaction.component.StringSelectInteractionEvent;
import net.dv8tion.jda.api.hooks.ListenerAdapter;
import org.jetbrains.annotations.NotNull;

import java.nio.file.Path;
import java.util.List;

public class StringSelectionComponent extends ListenerAdapter {

    @Override
    public void onStringSelectInteraction(@NotNull StringSelectInteractionEvent event) {
        final String componentId = event.getComponentId();
        final int uniqueId = event.getUniqueId();

        // Checked by ID first: Discord numbers every component in a message, so the
        // chest menu's unique ID could otherwise land on one of the role menus below.
        if (componentId.equals(CollectionChests.SELECT_ID)) {
            CollectionChests.handleSelect(event);
            return;
        }
        if (componentId.startsWith(Shop.FILTER_PREFIX)) {
            Shop.handleFilter(event);
            return;
        }
        if (componentId.startsWith(ListenBrainz.RANGE_SELECT_PREFIX)) {
            ListenBrainz.handleRangeSelect(event);
            return;
        }
        if (componentId.startsWith(QuestView.SELECT_PREFIX)) {
            QuestView.handleSelect(event);
            return;
        }
        if (componentId.equals(Transcribe.TRANSLATE_SELECT_ID)) {
            Transcribe.handleTranslateSelect(event);
            return;
        }


        switch (uniqueId) {
            case 3, 2 -> handleSelection(event);
            case 1 -> {

                MessageComponentTree componentTree = event.getMessage().getComponentTree();

                Member member = event.getMember();
                List<Long> roleIds = member.getRoles().stream().map(ISnowflake::getIdLong).toList();
                Guild guild = event.getGuild();
                String value = event.getValues().getFirst();

                if (guild != null) {
                    if (value.equalsIgnoreCase("minor")) {
                        toggleRole(member,guild,roleIds,1474718646428368970L);
                    }
                    else if (value.equalsIgnoreCase("teens")) {
                        toggleRole(member,guild,roleIds,1474718736807235584L);
                    }
                    else if (value.equalsIgnoreCase("tito")) {
                        toggleRole(member,guild,roleIds,1474718785834586173L);
                    }

                    event.editComponents(componentTree).useComponentsV2().flatMap(interactionHook -> interactionHook.sendMessage("Your age role is now updated!").setEphemeral(true)).queue();

                }

            }
        }

    }

    private void handleSelection(StringSelectInteractionEvent event) {
        Guild guild = event.getGuild();
        Member member = event.getMember();
        List<String> values = event.getValues();
        List<Long> memberRoleIds = member.getRoles().stream().map(ISnowflake::getIdLong).toList();
        MessageComponentTree componentTree = event.getMessage().getComponentTree();

        for (String value : values) {
            switch (value) {
                case "esp" -> toggleRole(member, guild, memberRoleIds, 1474704831577854083L);
                case "cl" -> toggleRole(member, guild, memberRoleIds, 1474704867514781798L);
                case "cap" -> toggleRole(member, guild, memberRoleIds, 1474704917397770341L);
                case "cm" -> toggleRole(member,guild,memberRoleIds,1474704941556961451L);
                case "vl" -> toggleRole(member,guild,memberRoleIds,1474704967095816263L);
                case "mocha" -> toggleRole(member,guild,memberRoleIds,1474704997370298388L);
                case "ic" -> toggleRole(member,guild,memberRoleIds,1474705033257025709L);
                case "matchalatte" -> toggleRole(member,guild,memberRoleIds,1474705056006668349L);
                case "sm" -> toggleRole(member,guild,memberRoleIds,1474705078861697176L);
                case "cd" -> toggleRole(member,guild,memberRoleIds,1474705101087051899L);
                case "by" -> toggleRole(member,guild,memberRoleIds,1474705125099704411L);
                case "lem" -> toggleRole(member,guild,memberRoleIds,1474705145911709887L);
                case "mt" -> toggleRole(member,guild,memberRoleIds,1474705171610075219L);
                case "peach" -> toggleRole(member,guild,memberRoleIds,1474705209719787581L);
                case "hazel" -> toggleRole(member,guild,memberRoleIds,1474705232884928582L);
                case "roblox" -> toggleRole(member,guild,memberRoleIds,1475031329270792343L);
                case "ml" -> toggleRole(member,guild,memberRoleIds,1475031360480477235L);
                case "dota2" -> toggleRole(member,guild,memberRoleIds,1475031397403070506L);
                case "minecraft" -> toggleRole(member,guild,memberRoleIds,1475031487215571107L);
                case "val" -> toggleRole(member,guild,memberRoleIds,1475031529611591761L);
                case "gta" -> toggleRole(member,guild,memberRoleIds,1475031629956386906L);
                case "cs2" -> toggleRole(member,guild,memberRoleIds,1475031422162042962L);
                case "lol" -> toggleRole(member,guild,memberRoleIds,1475031451740409856L);

            }
        }

        event.editComponents(componentTree)
                .useComponentsV2()
                .flatMap(hook -> hook.sendMessage("Your server profile is now updated, check it out").setEphemeral(true))
                .queue();
    }

    private void toggleRole(Member member, Guild guild, List<Long> memberRoleIds, long roleId) {
        if (memberRoleIds.contains(roleId)) {
            guild.removeRoleFromMember(member, guild.getRoleById(roleId)).queue();
        } else {
            addRoleToMember(member, guild, roleId);
        }
    }

    private void addRoleToMember(Member member, Guild guild, long roleIdLong) {
        Role role = guild.getRoleById(roleIdLong);
        if (role != null) {
            guild.addRoleToMember(member, role).queue();
        } else {
            System.out.println("Role ID " + roleIdLong + " is not in the server");
        }
    }


}
