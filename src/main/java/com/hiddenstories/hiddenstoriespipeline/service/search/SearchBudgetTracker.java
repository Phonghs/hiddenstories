package com.hiddenstories.hiddenstoriespipeline.service.search;

import lombok.Getter;
import lombok.extern.slf4j.Slf4j;

/**
 * Tracks search cost per episode in real-time.
 * Each episode gets a fresh tracker.
 * Layers check remaining budget before making paid calls.
 */
@Slf4j
@Getter
public class SearchBudgetTracker {

    private final double maxBudget;
    private double spent = 0.0;
    private int tavilySearchCount = 0;
    private int tavilyExtractCount = 0;
    private int serpQueryCount = 0;
    private int freeCallCount = 0;

    public SearchBudgetTracker(double maxBudget) {
        this.maxBudget = maxBudget;
    }

    public double remaining() {
        return maxBudget - spent;
    }

    public boolean canAfford(double cost) {
        return remaining() >= cost;
    }

    public void recordTavilySearch(double cost) {
        spent += cost;
        tavilySearchCount++;
        log.debug("Tavily search #{} — cost: ${}, total spent: ${}/{}",
                tavilySearchCount, cost, String.format("%.3f", spent), maxBudget);
    }

    public void recordTavilyExtract(double cost) {
        spent += cost;
        tavilyExtractCount++;
    }

    public void recordSerpQuery(double cost) {
        spent += cost;
        serpQueryCount++;
    }

    public void recordFreeCall() {
        freeCallCount++;
    }

    public String summary() {
        return String.format(
                "Search cost: $%.3f/$%.2f | Tavily: %d searches + %d extracts | SerpAPI: %d | Free: %d",
                spent, maxBudget, tavilySearchCount, tavilyExtractCount,
                serpQueryCount, freeCallCount);
    }
}
