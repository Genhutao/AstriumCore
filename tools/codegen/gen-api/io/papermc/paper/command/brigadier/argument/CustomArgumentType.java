package io.papermc.paper.command.brigadier.argument;

public interface CustomArgumentType<T extends java.lang.Object, N extends java.lang.Object> extends com.mojang.brigadier.arguments.ArgumentType<T> {
    T parse(com.mojang.brigadier.StringReader p0) throws com.mojang.brigadier.exceptions.CommandSyntaxException;
    default <S extends java.lang.Object> T parse(com.mojang.brigadier.StringReader p0, S p1) throws com.mojang.brigadier.exceptions.CommandSyntaxException { throw new UnsupportedOperationException("stub"); }
    com.mojang.brigadier.arguments.ArgumentType<N> getNativeType();
    default java.util.Collection<java.lang.String> getExamples() { throw new UnsupportedOperationException("stub"); }
    default <S extends java.lang.Object> java.util.concurrent.CompletableFuture<com.mojang.brigadier.suggestion.Suggestions> listSuggestions(com.mojang.brigadier.context.CommandContext<S> p0, com.mojang.brigadier.suggestion.SuggestionsBuilder p1) { throw new UnsupportedOperationException("stub"); }
    public interface Converted<T extends java.lang.Object, N extends java.lang.Object> extends io.papermc.paper.command.brigadier.argument.CustomArgumentType<T, N> {
        default T parse(com.mojang.brigadier.StringReader p0) throws com.mojang.brigadier.exceptions.CommandSyntaxException { throw new UnsupportedOperationException("stub"); }
        default <S extends java.lang.Object> T parse(com.mojang.brigadier.StringReader p0, S p1) throws com.mojang.brigadier.exceptions.CommandSyntaxException { throw new UnsupportedOperationException("stub"); }
        T convert(N p0) throws com.mojang.brigadier.exceptions.CommandSyntaxException;
        default <S extends java.lang.Object> T convert(N p0, S p1) throws com.mojang.brigadier.exceptions.CommandSyntaxException { throw new UnsupportedOperationException("stub"); }
    }
}
