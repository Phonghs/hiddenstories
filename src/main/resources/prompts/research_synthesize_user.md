Analyze these {{sourceCount}} search results about {{destination}}
and extract the dark/hidden aspects of this tourist destination.

=== RAW SEARCH RESULTS ===
{{searchResults}}
=== END RAW SEARCH RESULTS ===

From ONLY the data above, identify and structure findings into these
categories (skip any category that lacks real evidence):

1. Tourist scams — specific methods and reported cases
2. Environmental damage — pollution, ecosystem destruction, overdevelopment
3. Exploitation — labor, cultural, sexual exploitation
4. Safety incidents — documented accidents, crimes, cover-ups
5. Marketing vs reality — what tourism boards hide
6. Local conflicts — displacement, gentrification, protests
7. Historical dark side — colonial context, controversial tourism

For each finding:
- dramaScore (1-10): how compelling is this as a YouTube story?
- confidence: "high" (multiple sources) / "medium" (one solid source) / "low" (unverified)
- sourcesUsed: which search result URLs support this claim

Also extract any REAL media assets (images or videos) that appear in the
search results — direct URLs to photos from news articles, Wikipedia
Commons, press reports, documentary clips, etc. These will be used as
authentic visuals in the video. Only include URLs that end in image or
video extensions (.jpg, .jpeg, .png, .webp, .mp4, .webm), or that clearly
link to a media file. NEVER invent URLs — only copy URLs that literally
appear in the search results.

Return JSON:
{
  "destination": "{{destination}}",
  "aspects": [
    {
      "category": "scam",
      "title": "Short compelling title",
      "description": "What happens, how it works, who is affected...",
      "specificIncident": "Specific case with date/detail from sources, or null if none",
      "sources": ["url1", "url2"],
      "confidence": "high",
      "dramaScore": 8
    }
  ],
  "mediaAssets": [
    {
      "url": "https://example.com/photo.jpg",
      "type": "image",
      "caption": "Protest against overdevelopment, 2023",
      "sourceUrl": "https://news-site.com/article-123",
      "relatedAspect": "Environmental damage"
    }
  ],
  "dataQuality": {
    "totalSourcesAnalyzed": 0,
    "highConfidenceFindings": 0,
    "lowConfidenceFindings": 0,
    "gapsIdentified": ["categories with insufficient data"]
  }
}

Sort aspects by dramaScore descending. Only include findings with
actual evidence from the search results.