package me.blueslime.meteor.commands.api;

@FunctionalInterface
public interface CommandHandler {
    CommandResult execute(CommandContext context) throws Exception;
}
