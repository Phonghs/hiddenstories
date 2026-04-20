Review this YouTube script for issues:

{{scriptText}}

Check:
1. LEGAL — Any defamatory claims? Claims stated as fact without hedging?
2. FACTUAL — Anything that sounds exaggerated or fabricated?
3. TONE — Sections that sound preachy/judgmental instead of curious?
4. REAL NAMES — Any real place/business/hotel names that should be aliased?
5. LANGUAGE — Sentences over 20 words? Any word above B2 CEFR level? Any
   formal/academic tone that sounds like a documentary or newspaper instead
   of casual storytelling?
6. YOUTUBE POLICY — Check only these specific profanity rules. Do NOT flag
   profanity otherwise — it's intentional and part of the channel voice.
     a. ANY profanity (damn, hell, shit, fuck) in the first ~70 words
        (HOOK section) → flag. YouTube scans opening for ad eligibility.
     b. More than 2 total uses of "shit" / "fuck" / "bullshit" → flag excess.
     c. Profanity in the CTA / closing section → flag.
     d. Profanity targeted at a person, ethnicity, religion, or nationality
        → flag. (Generic frustration is fine.)
7. OVER-POLISH — Flag sections that sound like a scripted audiobook rather
   than a human telling a story over drinks. Signs: perfectly balanced
   sentences, three-adjective listings, paragraphs that end on tidy
   epiphanies, zero human reactions across a whole story beat.

Return ONLY a JSON array:
[{"type":"legal","sentence":"exact quote","suggestion":"how to fix"},
 {"type":"tone","sentence":"exact quote","suggestion":"rewrite as..."}]

If no issues: []
