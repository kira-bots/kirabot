#!/usr/bin/env python3
"""Third fresh final memory retrieval set (written 2026-12-05, before consonant-skeleton matching was measured).

The second final set (memory_retrieval_final2.py) was run once (run 47541170747), then its misses were studied to
design consonant-skeleton matching for Franco-Arabic and dialect spellings, so it no longer counts as independent
evidence. This set replaces it: written before any result of that change, never used to tune anything, and run once
by the live `memory-retrieval-live-final3` suite. Its concepts appear in none of the dev, held-out, first and second
final sets.

Each concept has one fact per persona space, written in that persona's language (English, Modern Standard Arabic,
Egyptian Arabic), with a different value per space. Each fact is asked about in eight variants: English, MSA,
Egyptian, Gulf, Levantine, Maghrebi, Franco-Arabic and Arabic-English code-switching. `expect` lists strings any one of
which identifies the right memory (checked against its display text and value, normalized). Synthetic; no real
personal data.

Writes app/shared/src/desktopTest/resources/evals/memory-retrieval-final3.json.
"""

import json
import os

C = [
    ("best_friend_name",
     ("My best friend is called Karim.", ["karim"]),
     ("صديقي المقرب اسمه يوسف.", ["يوسف"]),
     ("أعز صاحبة ليا اسمها نادين.", ["نادين"]),
     {"en": "What is my best friend's name?", "msa": "ما اسم صديقي المقرب؟", "eg": "أعز صاحب ليا اسمه ايه؟",
      "gulf": "وش اسم أعز ربعي؟", "lev": "شو اسم أعز صاحب إلي؟", "magh": "شنو سمية أحسن صاحب ديالي؟",
      "franco": "a3az sa7by esmo eh?", "mixed": "my best friend اسمه ايه؟"}),
    ("grocery_store",
     ("I do my grocery shopping at Carrefour.", ["carrefour"]),
     ("أشتري حاجيات البيت من سوق بنده.", ["بنده"]),
     ("بشتري طلبات البيت من سوبر ماركت خير زمان.", ["خير زمان"]),
     {"en": "Where do I buy my groceries?", "msa": "من أين أشتري حاجيات البيت؟", "eg": "انا بجيب طلبات البيت منين؟",
      "gulf": "من وين أشتري أغراض البيت؟", "lev": "من وين بشتري غراض البيت؟", "magh": "منين كنشري حوايج الدار؟",
      "franco": "ana bageeb talabat el beit mnein?", "mixed": "the groceries بجيبها منين؟"}),
    ("running_routine",
     ("I run five kilometres every Friday morning.", ["five kilometres", "5 km", "five km"]),
     ("أركض عشرة كيلومترات كل يوم سبت.", ["عشرة كيلومترات", "10 كيلو"]),
     ("بجري ٣ كيلو كل يوم الصبح على الكورنيش.", ["٣ كيلو", "3 كيلو", "الكورنيش"]),
     {"en": "How far do I usually run?", "msa": "كم كيلومترًا أركض عادة؟", "eg": "انا بجري كام كيلو؟",
      "gulf": "كم كيلو أركض؟", "lev": "قديش بركض كيلو؟", "magh": "شحال من كيلومتر كنجري؟",
      "franco": "ana bagry kam kilo?", "mixed": "my running كام كيلو؟"}),
    ("mechanic_name",
     ("My car mechanic is a guy named Hossam.", ["hossam"]),
     ("الميكانيكي الذي يصلح سيارتي اسمه سالم.", ["سالم"]),
     ("الميكانيكي بتاع عربيتي اسمه الأسطى عادل.", ["عادل"]),
     {"en": "Who fixes my car?", "msa": "من الميكانيكي الذي يصلح سيارتي؟", "eg": "مين الميكانيكي اللي بيصلح عربيتي؟",
      "gulf": "مين الميكانيكي اللي يصلّح سيارتي؟", "lev": "مين الميكانيكي اللي بيصلّحلي سيارتي؟", "magh": "شكون الميكانيسيان لي كيصلح ليا الطوموبيل؟",
      "franco": "meen el mekaneeky elly beysala7 3arabeyty?", "mixed": "my mechanic اسمه ايه؟"}),
    ("news_source",
     ("I get my news from the BBC.", ["bbc"]),
     ("أتابع الأخبار على قناة الجزيرة.", ["الجزيرة", "الجزيره"]),
     ("بتابع الأخبار من موقع مصراوي.", ["مصراوي"]),
     {"en": "Where do I get my news?", "msa": "من أين أتابع الأخبار؟", "eg": "انا بتابع الأخبار منين؟",
      "gulf": "من وين أتابع الأخبار؟", "lev": "من وين بتابع الأخبار؟", "magh": "منين كنتبع الأخبار؟",
      "franco": "ana bat2ra el akhbar mnein?", "mixed": "the news بتابعها منين؟"}),
    ("phone_carrier",
     ("My mobile carrier is Orange.", ["orange"]),
     ("مشغل هاتفي المحمول هو زين.", ["زين"]),
     ("الخط بتاعي اتصالات.", ["اتصالات"]),
     {"en": "Which mobile network am I on?", "msa": "ما شركة الاتصالات التي أستخدم خطها؟", "eg": "الخط بتاعي تبع انهي شركة؟",
      "gulf": "خطي من أي شركة؟", "lev": "خطي مع أي شركة؟", "magh": "النمرة ديالي ديال شمن شركة؟",
      "franco": "el 5at beta3y tab3 anhy sherka?", "mixed": "my phone line من انهي شركة؟"}),
    ("gaming_console",
     ("I play video games on a PlayStation 5.", ["playstation"]),
     ("أمارس الألعاب على جهاز إكس بوكس.", ["إكس بوكس", "اكس بوكس"]),
     ("بلعب جيمز على نينتندو سويتش.", ["نينتندو"]),
     {"en": "What console do I play games on?", "msa": "على أي جهاز ألعب الألعاب؟", "eg": "انا بلعب جيمز على ايه؟",
      "gulf": "وش الجهاز اللي ألعب عليه؟", "lev": "على شو بلعب ألعاب؟", "magh": "فشنو كنلعب الجيمز؟",
      "franco": "ana bal3ab games 3ala eh?", "mixed": "my gaming console ايه؟"}),
    ("club_membership",
     ("I am a member of the Heliopolis sporting club.", ["heliopolis"]),
     ("أنا عضو في نادي الصيد.", ["الصيد"]),
     ("أنا مشترك في نادي الجزيرة.", ["الجزيرة", "الجزيره"]),
     {"en": "Which club am I a member of?", "msa": "في أي نادٍ أنا عضو؟", "eg": "انا مشترك في انهي نادي؟",
      "gulf": "أنا عضو بأي نادي؟", "lev": "أنا مشترك بأي نادي؟", "magh": "فشمن نادي أنا مشترك؟",
      "franco": "ana moshtarek fe anhy nady?", "mixed": "the club اللي أنا مشترك فيه ايه؟"}),
    ("favorite_flower",
     ("My favourite flowers are tulips.", ["tulip"]),
     ("زهرتي المفضلة هي الياسمين.", ["الياسمين"]),
     ("أكتر ورد بحبه الورد البلدي.", ["الورد البلدي"]),
     {"en": "Which flowers do I like best?", "msa": "ما زهرتي المفضلة؟", "eg": "انا بحب انهي ورد أكتر؟",
      "gulf": "وش أكثر ورد أحبه؟", "lev": "شو أكتر ورد بحبه؟", "magh": "شنو الورد لي كنبغي كثر؟",
      "franco": "ana ba7eb anhy ward aktar?", "mixed": "my favourite flower ايه؟"}),
    ("vacation_month",
     ("I take my annual leave every August.", ["august"]),
     ("آخذ إجازتي السنوية في شهر ديسمبر.", ["ديسمبر"]),
     ("باخد أجازتي السنوية في شهر ٧.", ["شهر ٧", "شهر 7", "يوليو"]),
     {"en": "When do I take my yearly vacation?", "msa": "متى آخذ إجازتي السنوية؟", "eg": "انا باخد الأجازة السنوية امتى؟",
      "gulf": "متى آخذ إجازتي السنوية؟", "lev": "إيمتى باخد فرصتي السنوية؟", "magh": "فوقاش كناخد العطلة ديالي ديال العام؟",
      "franco": "ana bakhod el agaza el sanaweya emta?", "mixed": "my annual leave امتى؟"}),
    ("landlord_name",
     ("My landlord is Mr. Adel.", ["adel"]),
     ("مالك الشقة التي أسكنها اسمه الحاج منصور.", ["منصور"]),
     ("صاحب الشقة اللي أنا ساكن فيها اسمه عم فتحي.", ["فتحي"]),
     {"en": "Who is my landlord?", "msa": "من مالك الشقة التي أسكنها؟", "eg": "مين صاحب الشقة اللي أنا ساكن فيها؟",
      "gulf": "مين صاحب الشقة اللي ساكن فيها؟", "lev": "مين صاحب البيت اللي ساكن فيه؟", "magh": "شكون مول الدار لي ساكن فيها؟",
      "franco": "meen sa7b el sha2a elly ana saken feeha?", "mixed": "my landlord اسمه ايه؟"}),
    ("favorite_animal",
     ("My favourite animal is the dolphin.", ["dolphin"]),
     ("حيواني المفضل هو الحصان.", ["الحصان"]),
     ("أكتر حيوان بحبه القطط.", ["القطط"]),
     {"en": "What is my favourite animal?", "msa": "ما حيواني المفضل؟", "eg": "انا بحب انهي حيوان أكتر؟",
      "gulf": "وش أكثر حيوان أحبه؟", "lev": "شو أكتر حيوان بحبه؟", "magh": "شنو الحيوان لي كنبغي كثر؟",
      "franco": "ana ba7eb anhy 7ayawan aktar?", "mixed": "my favourite animal ايه؟"}),
    ("signature_dish",
     ("The dish I cook best is lasagne.", ["lasagne", "lasagna"]),
     ("أفضل طبق أطبخه هو المقلوبة.", ["المقلوبة", "المقلوبه"]),
     ("أحلى أكلة بعرف أعملها المحشي.", ["المحشي"]),
     {"en": "Which dish do I cook best?", "msa": "ما أفضل طبق أطبخه؟", "eg": "انا بعرف أعمل انهي أكلة أحسن حاجة؟",
      "gulf": "وش أحسن طبخة أسويها؟", "lev": "شو أطيب أكلة بعرف أطبخها؟", "magh": "شنو أحسن ماكلة كنعرف نطيب؟",
      "franco": "ana ba3raf a3mel anhy akla a7san 7aga?", "mixed": "my best dish اللي بطبخه ايه؟"}),
    ("online_course",
     ("I am taking a data science course on Coursera.", ["data science"]),
     ("أدرس دورة تصوير فوتوغرافي على منصة إدراك.", ["تصوير"]),
     ("باخد كورس جرافيك ديزاين أونلاين.", ["جرافيك"]),
     {"en": "Which online course am I taking?", "msa": "ما الدورة التي أدرسها عبر الإنترنت؟", "eg": "انا باخد كورس ايه أونلاين؟",
      "gulf": "وش الكورس اللي آخذه أونلاين؟", "lev": "شو الكورس اللي عم آخده أونلاين؟", "magh": "شنو الكور لي كنقرا أونلاين؟",
      "franco": "ana bakhod course eh online?", "mixed": "the online course بتاعي ايه؟"}),
    ("favorite_mall",
     ("My favourite mall is Mall of Arabia.", ["mall of arabia"]),
     ("مركز التسوق المفضل لدي هو مول الإمارات.", ["مول الإمارات", "مول الامارات"]),
     ("أكتر مول بحب أروحه سيتي ستارز.", ["سيتي ستارز"]),
     {"en": "Which mall do I like best?", "msa": "ما مركز التسوق المفضل لدي؟", "eg": "انا بحب أروح انهي مول أكتر؟",
      "gulf": "وش أكثر مول أحب أروح له؟", "lev": "شو أكتر مول بحب روح عليه؟", "magh": "شمن مول كنبغي نمشي ليه كثر؟",
      "franco": "ana ba7eb aro7 anhy mall aktar?", "mixed": "my favourite mall ايه؟"}),
    ("favorite_youtuber",
     ("The YouTuber I watch most is Veritasium.", ["veritasium"]),
     ("أكثر صانع محتوى أتابعه على يوتيوب هو الدحيح.", ["الدحيح"]),
     ("أكتر يوتيوبر بتفرج عليه أحمد الغندور.", ["الغندور"]),
     {"en": "Which YouTuber do I watch the most?", "msa": "من صانع المحتوى الذي أتابعه أكثر على يوتيوب؟", "eg": "انا بتفرج على انهي يوتيوبر أكتر؟",
      "gulf": "مين أكثر يوتيوبر أتابعه؟", "lev": "مين أكتر يوتيوبر بتابعه؟", "magh": "شكون اليوتيوبر لي كنتفرج فيه كثر؟",
      "franco": "ana bat2farrag 3ala anhy youtuber aktar?", "mixed": "the YouTuber اللي بتابعه أكتر مين؟"}),
    ("favorite_cartoon",
     ("My favourite childhood cartoon was Tom and Jerry.", ["tom and jerry"]),
     ("كان كرتوني المفضل في طفولتي هو كابتن ماجد.", ["كابتن ماجد"]),
     ("أكتر كرتون كنت بحبه وأنا صغير بكار.", ["بكار"]),
     {"en": "Which cartoon did I love as a kid?", "msa": "ما الكرتون المفضل في طفولتي؟", "eg": "انا كنت بحب انهي كرتون وأنا صغير؟",
      "gulf": "وش الكرتون اللي كنت أحبه وأنا صغير؟", "lev": "شو الكرتون اللي كنت حبه وأنا زغير؟", "magh": "شنو الرسوم المتحركة لي كنت كنبغي ملي كنت صغير؟",
      "franco": "ana kont ba7eb anhy cartoon w ana soghayar?", "mixed": "my childhood cartoon كان ايه؟"}),
    ("driving_licence_year",
     ("I got my driving licence in 2015.", ["2015"]),
     ("حصلت على رخصة القيادة في عام 2018.", ["2018"]),
     ("طلعت الرخصة سنة 2012.", ["2012"]),
     {"en": "When did I get my driving licence?", "msa": "متى حصلت على رخصة القيادة؟", "eg": "انا طلعت الرخصة امتى؟",
      "gulf": "متى طلعت رخصة السواقة؟", "lev": "إيمتى طلعت شهادة السواقة؟", "magh": "فوقاش خديت البيرمي؟",
      "franco": "ana tala3t el rokhsa emta?", "mixed": "my driving licence طلعتها امتى؟"}),
    ("brother_in_law_name",
     ("My brother-in-law is called Wael.", ["wael"]),
     ("زوج أختي اسمه حسام.", ["حسام"]),
     ("جوز أختي اسمه شريف.", ["شريف"]),
     {"en": "What is my brother-in-law's name?", "msa": "ما اسم زوج أختي؟", "eg": "جوز أختي اسمه ايه؟",
      "gulf": "وش اسم زوج أختي؟", "lev": "شو اسم جوز أختي؟", "magh": "شنو سمية راجل ختي؟",
      "franco": "goz o5ty esmo eh?", "mixed": "my sister's husband اسمه ايه؟"}),
    ("nephew_name",
     ("My nephew is called Adam.", ["adam"]),
     ("اسم ابن أخي زياد.", ["زياد"]),
     ("ابن أختي اسمه مالك.", ["مالك"]),
     {"en": "What is my nephew called?", "msa": "ما اسم ابن أخي؟", "eg": "ابن أختي اسمه ايه؟",
      "gulf": "وش اسم ولد أخوي؟", "lev": "شو اسم ابن أختي؟", "magh": "شنو سمية ولد ختي؟",
      "franco": "ebn o5ty esmo eh?", "mixed": "my nephew اسمه ايه؟"}),
]

# Questions no stored memory answers: retrieval should find nothing strong.
CONTROLS = [
    "What is the boiling point of water?", "ما هي عاصمة أستراليا؟", "ازاي اعمل كيكة شوكولاتة؟",
    "شو يعني تضخم اقتصادي؟", "who wrote Hamlet", "اشرحلي يعني ايه بلوك تشين",
    "وش أطول برج في العالم؟", "شنو هي أكبر مدينة فالمغرب؟", "ezay a3mel CV kwayes?",
    "how many bones are in the human body", "اكتبلي رسالة شكر لمديري", "ما هو أعمق محيط في العالم؟",
]

PERSONAS = [("Mem EN", "en"), ("Mem MSA", "msa"), ("Mem EG", "eg")]
VARIANTS = ["en", "msa", "eg", "gulf", "lev", "magh", "franco", "mixed"]


def build():
    facts, questions = [], []
    for concept, en, msa, eg, qs in C:
        for (space, lang), (turn, expect) in zip(PERSONAS, (en, msa, eg)):
            facts.append({"id": f"t-{concept}-{lang}", "concept": concept, "space": space, "lang": lang, "turn": turn, "expect": expect})
            for v in VARIANTS:
                questions.append({"id": f"t-{concept}-{lang}-q{v}", "concept": concept, "space": space, "factLang": lang,
                                  "variant": v, "query": qs[v], "expect": expect})
    controls = [{"id": f"t-ctl-{i:02d}-{space.split()[-1].lower()}", "space": space, "query": q}
                for i, q in enumerate(CONTROLS) for space, _ in PERSONAS]
    return {
        "about": "Third fresh final memory retrieval set, written 2026-12-05 before consonant-skeleton matching was measured; "
                 "generated by testing/evals/memory_retrieval_final3.py. Run once. Concepts disjoint from the dev, held-out, "
                 "first and second final sets.",
        "split": "final3",
        "personas": [{"space": s, "lang": l} for s, l in PERSONAS],
        "facts": facts,
        "questions": questions,
        "controls": controls,
    }


if __name__ == "__main__":
    out = os.path.join(os.path.dirname(__file__), "..", "..", "app", "shared", "src", "desktopTest", "resources", "evals",
                       "memory-retrieval-final3.json")
    data = build()
    with open(out, "w", encoding="utf-8") as f:
        json.dump(data, f, ensure_ascii=False, indent=1)
        f.write("\n")
    print(f"{len(data['facts'])} facts, {len(data['questions'])} questions, {len(data['controls'])} controls -> {os.path.normpath(out)}")
