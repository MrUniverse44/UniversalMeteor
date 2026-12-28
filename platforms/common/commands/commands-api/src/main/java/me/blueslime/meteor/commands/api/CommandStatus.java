package me.blueslime.meteor.commands.api;

public enum CommandStatus {
    SUCCESS,
    UNKNOWN_COMMAND,
    UNKNOWN_SUBCOMMAND,
    INCOMPLETE,
    INVALID_ARGUMENT,
    DENIED,
    UNSUPPORTED,
    BUSY,
    CANCELLED,
    FAILED
}
