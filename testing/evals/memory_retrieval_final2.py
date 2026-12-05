#!/usr/bin/env python3
"""Second fresh final memory retrieval set (written 2026-12-05, before the memory query rewrite was measured).

The first final set (memory_retrieval_final.py) was run once, then its misses were studied to design the hard-case
query rewrite and the router's family and relative-clause rules, so it no longer counts as independent evidence. This
set replaces it: written before any result of that change, never used to tune anything, and run once by the live
`memory-retrieval-live-final2` suite. Its concepts appear in none of the dev, held-out and first final sets.

Each concept has one fact per persona space, written in that persona's language (English, Modern Standard Arabic,
Egyptian Arabic), with a different value per space. Each fact is asked about in eight variants: English, MSA,
Egyptian, Gulf, Levantine, Maghrebi, Franco-Arabic and Arabic-English code-switching. `expect` lists strings any one of
which identifies the right memory (checked against its display text and value, normalized). Synthetic; no real
personal data.

Writes app/shared/src/desktopTest/resources/evals/memory-retrieval-final2.json.
"""

import json
import os

C = [
    ("favorite_app",
     ("The app I use most is Duolingo.", ["duolingo"]),
     ("التطبيق الذي أستخدمه أكثر شيء هو تيليجرام.", ["تيليجرام", "تليجرام"]),
     ("أكتر أبلكيشن بستخدمه انستاباي.", ["انستاباي"]),
     {"en": "Which app do I use the most?", "msa": "ما التطبيق الذي أستخدمه أكثر؟", "eg": "انا بستخدم انهي أبلكيشن أكتر حاجة؟",
      "gulf": "وش أكثر تطبيق أستخدمه؟", "lev": "شو أكتر تطبيق بستعمله؟", "magh": "شنو أكثر تطبيق كنستعمل؟",
      "franco": "ana bastakhdem anhy app aktar 7aga?", "mixed": "the app اللي بستخدمه أكتر ايه؟"}),
    ("coworker_name",
     ("The colleague who sits next to me is called Rania.", ["rania"]),
     ("زميلي الذي يجلس بجانبي في العمل اسمه طارق.", ["طارق"]),
     ("الزميلة اللي قاعدة جنبي في الشغل اسمها هبة.", ["هبة", "هبه"]),
     {"en": "Who sits next to me at work?", "msa": "ما اسم زميلي الذي يجلس بجانبي؟", "eg": "مين اللي قاعد جنبي في الشغل؟",
      "gulf": "مين اللي يجلس جنبي بالدوام؟", "lev": "مين اللي قاعد حدي بالشغل؟", "magh": "شكون لي جالس حدايا فالخدمة؟",
      "franco": "meen elly 2a3ed ganby fel sho8l?", "mixed": "my colleague اللي جنبي اسمه ايه؟"}),
    ("aunt_job",
     ("My aunt Hoda works as a nurse.", ["nurse"]),
     ("تعمل عمتي سعاد معلمة لغة عربية.", ["معلمة", "معلمه"]),
     ("خالتي منى شغالة صيدلانية.", ["صيدلانية", "صيدلانيه"]),
     {"en": "What does my aunt do?", "msa": "ما مهنة عمتي؟", "eg": "خالتي بتشتغل ايه؟",
      "gulf": "خالتي وش تشتغل؟", "lev": "خالتي شو بتشتغل؟", "magh": "خالتي شنو كتخدم؟",
      "franco": "5alty betshta8al eh?", "mixed": "my aunt شغلها ايه؟"}),
    ("board_game",
     ("My favourite board game is Monopoly.", ["monopoly"]),
     ("لعبتي اللوحية المفضلة هي الشطرنج.", ["الشطرنج"]),
     ("أكتر لعبة بحب ألعبها مع صحابي الطاولة.", ["الطاولة", "الطاوله"]),
     {"en": "Which board game do I enjoy most?", "msa": "ما لعبتي اللوحية المفضلة؟", "eg": "انا بحب ألعب ايه مع صحابي؟",
      "gulf": "وش اللعبة اللي أحب ألعبها مع ربعي؟", "lev": "شو اللعبة اللي بحب إلعبها مع رفقاتي؟", "magh": "شنو اللعبة لي كنبغي نلعب مع صحابي؟",
      "franco": "ana ba7eb al3ab eh ma3 sa7aby?", "mixed": "my favourite game مع صحابي ايه؟"}),
    ("breakfast",
     ("I usually have oatmeal for breakfast.", ["oatmeal", "oats"]),
     ("أتناول عادة الفول على الإفطار.", ["الفول"]),
     ("بفطر عادةً بيض بالبسطرمة.", ["بسطرمة", "بسطرمه"]),
     {"en": "What do I normally eat for breakfast?", "msa": "ماذا أتناول عادة على الإفطار؟", "eg": "انا بفطر ايه عادةً؟",
      "gulf": "وش أفطر عادة؟", "lev": "شو بفطر عادةً؟", "magh": "شنو كنفطر عادة؟",
      "franco": "ana bafetar eh 3adatan?", "mixed": "breakfast بتاعي عادةً ايه؟"}),
    ("pharmacy",
     ("I buy my medicine from El Ezaby pharmacy.", ["ezaby"]),
     ("أشتري أدويتي من صيدلية سيف.", ["سيف"]),
     ("بجيب الدوا من صيدلية رشدي.", ["رشدي"]),
     {"en": "Which pharmacy do I go to?", "msa": "من أي صيدلية أشتري أدويتي؟", "eg": "انا بجيب الدوا منين؟",
      "gulf": "من وين أشتري دواي؟", "lev": "من وين بجيب الدوا؟", "magh": "منين كنشري الدوا؟",
      "franco": "ana bageeb el dawa mnein?", "mixed": "my pharmacy اسمها ايه؟"}),
    ("watch_brand",
     ("I wear a Casio watch.", ["casio"]),
     ("أرتدي ساعة من نوع سيكو.", ["سيكو"]),
     ("الساعة اللي بلبسها نوعها سواتش.", ["سواتش"]),
     {"en": "What brand is my watch?", "msa": "ما نوع ساعتي؟", "eg": "الساعة اللي بلبسها نوعها ايه؟",
      "gulf": "ساعتي وش نوعها؟", "lev": "ساعتي شو نوعها؟", "magh": "المونطر ديالي شنو نوعو؟",
      "franco": "el sa3a elly balbesha no3ha eh?", "mixed": "my watch نوعها ايه؟"}),
    ("podcast",
     ("I listen to the podcast Lex Fridman every week.", ["lex fridman", "fridman"]),
     ("أستمع كل أسبوع إلى بودكاست فنجان.", ["فنجان"]),
     ("بسمع كل أسبوع بودكاست الدحيح.", ["الدحيح"]),
     {"en": "Which podcast do I follow?", "msa": "ما البودكاست الذي أستمع إليه؟", "eg": "انا بسمع انهي بودكاست؟",
      "gulf": "وش البودكاست اللي أسمعه؟", "lev": "شو البودكاست اللي بسمعه؟", "magh": "شنو البودكاست لي كنسمع؟",
      "franco": "ana basma3 anhy podcast?", "mixed": "the podcast اللي بسمعه ايه؟"}),
    ("childhood_friend",
     ("My childhood friend is named Omar.", ["omar"]),
     ("صديق طفولتي اسمه زياد.", ["زياد"]),
     ("صاحبي من وأنا صغير اسمه عصام.", ["عصام"]),
     {"en": "What's the name of my childhood friend?", "msa": "ما اسم صديق طفولتي؟", "eg": "صاحبي من وانا صغير اسمه ايه؟",
      "gulf": "ربيعي من وأنا صغير وش اسمه؟", "lev": "رفيقي من وأنا زغير شو اسمه؟", "magh": "صاحبي من الصغر شنو سميتو؟",
      "franco": "sa7bi mn wana soghayar esmo eh?", "mixed": "my childhood friend اسمه ايه؟"}),
    ("parking",
     ("I park my car on level B2.", ["b2"]),
     ("أركن سيارتي في الطابق السفلي الثالث.", ["الثالث"]),
     ("بركن العربية في الجراج اللي ورا العمارة.", ["الجراج"]),
     {"en": "Where do I park my car?", "msa": "أين أركن سيارتي؟", "eg": "انا بركن العربية فين؟",
      "gulf": "وين أوقف سيارتي؟", "lev": "وين بصف سيارتي؟", "magh": "فين كنحط الطوموبيل ديالي؟",
      "franco": "ana barkan el 3arabeya fein?", "mixed": "my car بركنها فين؟"}),
    ("language_learning",
     ("I'm learning Japanese at the moment.", ["japanese"]),
     ("أتعلم اللغة الإسبانية حاليًا.", ["الإسبانية", "الاسبانيه"]),
     ("بتعلم ألماني اليومين دول.", ["ألماني", "الماني"]),
     {"en": "Which language am I learning now?", "msa": "ما اللغة التي أتعلمها حاليًا؟", "eg": "انا بتعلم لغة ايه دلوقتي؟",
      "gulf": "وش اللغة اللي أتعلمها هالأيام؟", "lev": "شو اللغة اللي عم إتعلمها هلق؟", "magh": "شنو اللغة لي كنتعلم دابا؟",
      "franco": "ana bat3allem loghet eh delwa2ty?", "mixed": "the language اللي بتعلمها ايه؟"}),
    ("poet",
     ("My favourite poet is Rumi.", ["rumi"]),
     ("شاعري المفضل هو المتنبي.", ["المتنبي"]),
     ("أكتر شاعر بحبه صلاح جاهين.", ["صلاح جاهين"]),
     {"en": "Who is my favourite poet?", "msa": "من هو شاعري المفضل؟", "eg": "انا بحب انهي شاعر أكتر؟",
      "gulf": "مين شاعري المفضل؟", "lev": "مين الشاعر اللي بحبه أكتر شي؟", "magh": "شكون الشاعر لي كنبغي بزاف؟",
      "franco": "ana ba7eb anhy sha3er aktar?", "mixed": "my favourite poet مين؟"}),
    ("perfume",
     ("I wear Sauvage by Dior.", ["sauvage"]),
     ("عطري المفضل هو عود الملكي.", ["عود الملكي"]),
     ("البرفان اللي بحطه دايمًا بلو دي شانيل.", ["بلو دي شانيل"]),
     {"en": "What perfume do I wear?", "msa": "ما هو عطري المفضل؟", "eg": "البرفان اللي بحطه ايه؟",
      "gulf": "وش عطري؟", "lev": "شو العطر اللي بحطه؟", "magh": "شنو الريحة لي كندير؟",
      "franco": "el perfume elly ba7otto eh?", "mixed": "my perfume ايه؟"}),
    ("coach_name",
     ("My personal trainer is called Mark.", ["mark"]),
     ("مدربي الشخصي في النادي اسمه خالد.", ["خالد"]),
     ("الكوتش بتاعي في الجيم اسمه كابتن حمادة.", ["حمادة", "حماده"]),
     {"en": "What's my trainer's name?", "msa": "ما اسم مدربي الشخصي؟", "eg": "الكوتش بتاعي اسمه ايه؟",
      "gulf": "مدربي بالنادي وش اسمه؟", "lev": "المدرب تبعي بالنادي شو اسمه؟", "magh": "الكوتش ديالي شنو سميتو؟",
      "franco": "el coach beta3y esmo eh?", "mixed": "my trainer اسمه ايه؟"}),
    ("first_car",
     ("My first car was a Fiat 128.", ["fiat"]),
     ("كانت أول سيارة امتلكتها من نوع لادا.", ["لادا"]),
     ("أول عربية جبتها كانت شاهين.", ["شاهين"]),
     {"en": "What was my first car?", "msa": "ما أول سيارة امتلكتها؟", "eg": "أول عربية جبتها كانت ايه؟",
      "gulf": "وش أول سيارة كانت عندي؟", "lev": "شو أول سيارة كانت معي؟", "magh": "شنو أول طوموبيل كانت عندي؟",
      "franco": "awel 3arabeya gebtaha kanet eh?", "mixed": "my first car كانت ايه؟"}),
    ("beach",
     ("My favourite beach is in Sahl Hasheesh.", ["sahl hasheesh"]),
     ("شاطئي المفضل في مرسى علم.", ["مرسى علم", "مرسي علم"]),
     ("أحلى بحر بحبه في العين السخنة.", ["العين السخنة", "السخنه"]),
     {"en": "Which beach do I like best?", "msa": "ما هو شاطئي المفضل؟", "eg": "انا بحب انهي بحر أكتر؟",
      "gulf": "وش أحب شاطئ عندي؟", "lev": "شو البحر اللي بحبه أكتر شي؟", "magh": "شمن بحر كنبغي كثر؟",
      "franco": "ana ba7eb anhy ba7r aktar?", "mixed": "my favourite beach فين؟"}),
    ("cafe",
     ("I work from Cilantro café on Fridays.", ["cilantro"]),
     ("أفضّل الجلوس في مقهى ريش.", ["ريش"]),
     ("بقعد عادةً في كافيه بيانو.", ["بيانو"]),
     {"en": "Which café do I usually go to?", "msa": "ما المقهى الذي أفضّله؟", "eg": "انا بقعد في انهي كافيه؟",
      "gulf": "وش الكوفي اللي أروحه عادة؟", "lev": "بأي كافيه بقعد عادةً؟", "magh": "فشمن قهوة كنجلس عادة؟",
      "franco": "ana ba23od f anhy cafe?", "mixed": "my usual café ايه؟"}),
    ("sister_in_law",
     ("My sister-in-law is named Sophie.", ["sophie"]),
     ("اسم زوجة أخي نادين.", ["نادين"]),
     ("مرات أخويا اسمها شيماء.", ["شيماء", "شيما"]),
     {"en": "What's my sister-in-law called?", "msa": "ما اسم زوجة أخي؟", "eg": "مرات أخويا اسمها ايه؟",
      "gulf": "حرمة أخوي وش اسمها؟", "lev": "مرت خيي شو اسمها؟", "magh": "مرات خويا شنو سميتها؟",
      "franco": "merat a5oya esmaha eh?", "mixed": "my sister-in-law اسمها ايه؟"}),
    ("football_player",
     ("My favourite footballer is Salah.", ["salah"]),
     ("لاعبي المفضل هو رياض محرز.", ["محرز"]),
     ("أكتر لاعب كورة بحبه أبو تريكة.", ["أبو تريكة", "ابو تريكه"]),
     {"en": "Who is my favourite football player?", "msa": "من هو لاعبي المفضل؟", "eg": "انا بحب انهي لاعب كورة أكتر؟",
      "gulf": "مين لاعبي المفضل؟", "lev": "مين اللاعب اللي بحبه أكتر شي؟", "magh": "شكون اللاعب لي كنبغي بزاف؟",
      "franco": "ana ba7eb anhy la3eb kora aktar?", "mixed": "my favourite player مين؟"}),
    ("dog_walker",
     ("Sameh walks my dog in the mornings.", ["sameh"]),
     ("يأخذ جاري فادي كلبي في نزهة كل صباح.", ["فادي"]),
     ("اللي بيمشي الكلب بتاعي الصبح اسمه عم رجب.", ["رجب"]),
     {"en": "Who walks my dog in the morning?", "msa": "من يأخذ كلبي في نزهة الصباح؟", "eg": "مين اللي بيمشي الكلب بتاعي الصبح؟",
      "gulf": "مين يطلّع كلبي الصبح؟", "lev": "مين بيمشّي كلبي الصبح؟", "magh": "شكون لي كيخرج الكلب ديالي فالصباح؟",
      "franco": "meen elly beymashy el kalb beta3y el sob7?", "mixed": "my dog walker مين؟"}),
]

# Questions no stored memory answers: retrieval should find nothing strong.
CONTROLS = [
    "What is the speed of light?", "ما هي أكبر صحراء في العالم؟", "ازاي اعمل شوربة عدس؟",
    "شو الفرق بين الفيروس والبكتيريا؟", "who painted the Mona Lisa", "اشرحلي يعني ايه ذكاء اصطناعي",
    "وش أسرع حيوان في العالم؟", "شنو هي أقدم مدينة في المغرب؟", "ezay a3mel password 2awy?",
    "how many minutes are in a day", "اكتبلي تهنئة بالعيد", "ما هو أطول نهر في أفريقيا؟",
]

PERSONAS = [("Mem EN", "en"), ("Mem MSA", "msa"), ("Mem EG", "eg")]
VARIANTS = ["en", "msa", "eg", "gulf", "lev", "magh", "franco", "mixed"]


def build():
    facts, questions = [], []
    for concept, en, msa, eg, qs in C:
        for (space, lang), (turn, expect) in zip(PERSONAS, (en, msa, eg)):
            facts.append({"id": f"g-{concept}-{lang}", "concept": concept, "space": space, "lang": lang, "turn": turn, "expect": expect})
            for v in VARIANTS:
                questions.append({"id": f"g-{concept}-{lang}-q{v}", "concept": concept, "space": space, "factLang": lang,
                                  "variant": v, "query": qs[v], "expect": expect})
    controls = [{"id": f"g-ctl-{i:02d}-{space.split()[-1].lower()}", "space": space, "query": q}
                for i, q in enumerate(CONTROLS) for space, _ in PERSONAS]
    return {
        "about": "Second fresh final memory retrieval set, written 2026-12-05 before the hard-case query rewrite was measured; "
                 "generated by testing/evals/memory_retrieval_final2.py. Run once. Concepts disjoint from the dev, held-out "
                 "and first final sets.",
        "split": "final2",
        "personas": [{"space": s, "lang": l} for s, l in PERSONAS],
        "facts": facts,
        "questions": questions,
        "controls": controls,
    }


if __name__ == "__main__":
    out = os.path.join(os.path.dirname(__file__), "..", "..", "app", "shared", "src", "desktopTest", "resources", "evals",
                       "memory-retrieval-final2.json")
    data = build()
    with open(out, "w", encoding="utf-8") as f:
        json.dump(data, f, ensure_ascii=False, indent=1)
        f.write("\n")
    print(f"{len(data['facts'])} facts, {len(data['questions'])} questions, {len(data['controls'])} controls -> {os.path.normpath(out)}")
