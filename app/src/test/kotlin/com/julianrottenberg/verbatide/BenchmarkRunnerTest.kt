package com.julianrottenberg.verbatide

import org.junit.Assert.assertEquals
import org.junit.Test

class BenchmarkRunnerTest {
    private val eligible =
        listOf(Provider.OPENAI, Provider.GROQ, Provider.MISTRAL, Provider.FAL, Provider.CUSTOM)

    @Test
    fun candidatesKeepChainOrderThenAddReadyOffChainProviders() {
        val result =
            BenchmarkRunner.candidates(
                chain = listOf(Provider.MISTRAL, Provider.GROQ),
                eligible = eligible,
                hasKey = { it != Provider.CUSTOM },
                ready = { true },
            )
        assertEquals(listOf(Provider.MISTRAL, Provider.GROQ, Provider.OPENAI, Provider.FAL), result)
    }

    @Test
    fun candidatesSkipProvidersWithoutAKey() {
        val result =
            BenchmarkRunner.candidates(
                chain = listOf(Provider.OPENAI),
                eligible = eligible,
                hasKey = { it == Provider.OPENAI },
                ready = { true },
            )
        assertEquals(listOf(Provider.OPENAI), result)
    }

    @Test
    fun candidatesSkipOffChainProvidersThatAreNotReady() {
        // Custom has a key but no URL, so it must not be benchmarked.
        val result =
            BenchmarkRunner.candidates(
                chain = listOf(Provider.OPENAI),
                eligible = eligible,
                hasKey = { true },
                ready = { it != Provider.CUSTOM },
            )
        assertEquals(listOf(Provider.OPENAI, Provider.GROQ, Provider.MISTRAL, Provider.FAL), result)
    }

    @Test
    fun candidatesNeverDuplicateAChainProvider() {
        val result =
            BenchmarkRunner.candidates(
                chain = listOf(Provider.MISTRAL),
                eligible = listOf(Provider.MISTRAL),
                hasKey = { true },
                ready = { true },
            )
        assertEquals(listOf(Provider.MISTRAL), result)
    }
}
