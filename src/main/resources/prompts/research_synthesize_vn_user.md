Analyze these {{sourceCount}} search results about {{destination}} (Vietnam).
Most sources are in VIETNAMESE — translate and synthesize into English.

=== RAW SEARCH RESULTS ===
{{searchResults}}
=== END RAW SEARCH RESULTS ===

From the data above, extract the dark/hidden aspects of {{destination}}.
Focus on what makes Vietnamese destinations specifically interesting:

1. "Chặt chém" culture — tourist price gouging, specific reported cases
   (How much were tourists overcharged? Which businesses? Was there government action?)

2. Environmental problems — trash, pollution, overdevelopment,
   destruction of natural beauty for construction projects

3. Safety & infrastructure — traffic danger, construction near tourist areas,
   drowning incidents, food safety violations

4. Tourist traps & scams — rigged taxis, fake tour operators,
   bait-and-switch hotels, forced shopping stops

5. Cultural friction — behavior conflicts between tourists and locals,
   dress code violations at temples, disrespectful tourism

6. Government & regulation failures — corruption in tourism licensing,
   illegal construction, ignored safety reports, cover-ups after incidents

7. The "Instagram vs reality" gap — what social media shows vs
   what actually awaits tourists

8. Labor exploitation — low-wage tourism workers, child labor in
   tourist areas, street vendor harassment by authorities

For each finding, provide:
- dramaScore (1-10): storytelling potential for YouTube
- confidence: "high" / "medium" / "low"
- originalVietnamese: key Vietnamese quote or term if relevant
  (this helps the script feel authentic)
- sourcesUsed: which search result URLs support this

ALSO extract real media assets — direct URLs to images/videos that
literally appear in the search results (news photos, Wikipedia Commons
images, documentary stills). These illustrate the story with authentic
visuals. Only include URLs that end in .jpg/.jpeg/.png/.webp/.mp4/.webm
or clearly link to a media file. NEVER invent URLs.

Return JSON:
{
  "destination": "{{destination}}",
  "country": "Vietnam",
  "aspects": [
    {
      "category": "price_gouging",
      "title": "The Seafood Restaurant Trap",
      "description": "English description of what happens...",
      "specificIncident": "In January 2024, VnExpress reported that a tourist from Hanoi was charged 5 million VND for...",
      "originalVietnamese": "Nhà hàng hải sản bị tố chặt chém du khách",
      "sources": ["url1", "url2"],
      "confidence": "high",
      "dramaScore": 8
    }
  ],
  "mediaAssets": [
    {
      "url": "https://vnexpress.net/image.jpg",
      "type": "image",
      "caption": "Ảnh minh họa từ VnExpress",
      "sourceUrl": "https://vnexpress.net/article-123",
      "relatedAspect": "Chặt chém"
    }
  ],
  "culturalContext": {
    "usefulVietnameseTerms": [
      {"term": "chặt chém", "meaning": "price gouging / rip-off", "pronunciation": "chat chem"},
      {"term": "cò mồi", "meaning": "touts / hustlers", "pronunciation": "kaw moy"}
    ],
    "localPerspective": "Brief note on how locals view tourism in this area"
  },
  "dataQuality": {
    "totalSourcesAnalyzed": 0,
    "vietnameseSourceCount": 0,
    "englishSourceCount": 0,
    "highConfidenceFindings": 0,
    "gapsIdentified": ["categories without enough data"]
  }
}

Sort aspects by dramaScore descending.
Only include findings with actual evidence from the search results.