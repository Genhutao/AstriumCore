package com.mcchajian.rt.command;

/** Functions keep mandatory members for execution-time diagnostics; optional members must exist. */
final class FunctionTags extends DataPackTags {
    FunctionTags() { super("function"); }

    @Override boolean memberExists(String id) { return CommandFunctions.functionExists(id); }
}
