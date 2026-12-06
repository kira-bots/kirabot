#!/usr/bin/env python3
"""Fourth fresh final memory retrieval set (written 2026-12-05, before the fallback memory search was measured on it).

The third final set (memory_retrieval_final3.py) was run once (run 47551587905) and then summarized to find why some
questions searched no memory; the fix was tuned on the dev and second final sets only. This set is the evidence for
the merged code: written before any result of it, never used to tune anything, and run once by the live
`memory-retrieval-live-final4` suite. Its concepts appear in none of the dev, held-out, first, second and third final
sets.

Each concept has one fact per persona space, written in that persona's language (English, Modern Standard Arabic,
Egyptian Arabic), with a different value per space. Each fact is asked about in eight variants: English, MSA,
Egyptian, Gulf, Levantine, Maghrebi, Franco-Arabic and Arabic-English code-switching. `expect` lists strings any one of
which identifies the right memory (checked against its display text and value, normalized). Synthetic; no real
personal data.

Writes app/shared/src/desktopTest/resources/evals/memory-retrieval-final4.json.
"""

import json
import os

C = [
    ("tailor_name",
     ("My tailor is a man called Fawzy.", ["fawzy"]),
     ("الخياط الذي يفصّل ملابسي اسمه منير.", ["منير"]),
     ("الترزي بتاعي اسمه عم رجب.", ["رجب"]),
     {"en": "Who is my tailor?", "msa": "من الخياط الذي يفصّل ملابسي؟", "eg": "مين الترزي بتاعي؟",
      "gulf": "مين الخياط اللي يفصّل ثيابي؟", "lev": "مين الخيّاط تبعي؟", "magh": "شكون الخياط ديالي؟",
      "franco": "meen el tarzy beta3y?", "mixed": "my tailor اسمه ايه؟"}),
    ("favorite_bakery",
     ("I buy my bread from Paul bakery.", ["paul"]),
     ("أشتري الخبز من مخبز الأمل.", ["الأمل", "الامل"]),
     ("بجيب العيش من فرن الشامي.", ["الشامي"]),
     {"en": "Which bakery do I buy bread from?", "msa": "من أي مخبز أشتري الخبز؟", "eg": "انا بجيب العيش منين؟",
      "gulf": "من وين أشتري الخبز؟", "lev": "من أي فرن بشتري الخبز؟", "magh": "منين كنشري الخبز؟",
      "franco": "ana bageeb el 3eish mnein?", "mixed": "the bakery اللي بجيب منه العيش ايه؟"}),
    ("swimming_day",
     ("I go swimming every Tuesday evening.", ["tuesday"]),
     ("أمارس السباحة كل يوم خميس.", ["الخميس"]),
     ("بعوم كل يوم جمعة الصبح.", ["الجمعة", "الجمعه"]),
     {"en": "Which day do I go swimming?", "msa": "في أي يوم أمارس السباحة؟", "eg": "انا بعوم يوم ايه؟",
      "gulf": "أي يوم أسبح؟", "lev": "أي يوم بسبح؟", "magh": "شمن نهار كنعوم؟",
      "franco": "ana ba3oom yom eh?", "mixed": "my swimming day امتى؟"}),
    ("cousin_city",
     ("My cousin Rami lives in Berlin.", ["berlin"]),
     ("ابن عمي يعيش في مدينة الرياض.", ["الرياض"]),
     ("ابن خالتي عايش في أسوان.", ["أسوان", "اسوان"]),
     {"en": "Which city does my cousin live in?", "msa": "في أي مدينة يعيش ابن عمي؟", "eg": "ابن خالتي عايش فين؟",
      "gulf": "ولد عمي وين ساكن؟", "lev": "ابن عمي وين ساكن؟", "magh": "ولد عمي فين ساكن؟",
      "franco": "ebn 5alty 3ayesh fein?", "mixed": "my cousin ساكن فين؟"}),
    ("favorite_juice",
     ("My favourite juice is pomegranate juice.", ["pomegranate"]),
     ("عصيري المفضل هو عصير البرتقال.", ["البرتقال"]),
     ("أكتر عصير بحبه القصب.", ["القصب"]),
     {"en": "What juice do I like best?", "msa": "ما عصيري المفضل؟", "eg": "انا بحب انهي عصير أكتر؟",
      "gulf": "وش أكثر عصير أحبه؟", "lev": "شو أطيب عصير بحبه؟", "magh": "شنو العصير لي كنبغي كثر؟",
      "franco": "ana ba7eb anhy 3aseer aktar?", "mixed": "my favourite juice ايه؟"}),
    ("car_color",
     ("My car is dark blue.", ["blue"]),
     ("لون سيارتي أبيض.", ["أبيض", "ابيض"]),
     ("عربيتي لونها فضي.", ["فضي"]),
     {"en": "What colour is my car?", "msa": "ما لون سيارتي؟", "eg": "عربيتي لونها ايه؟",
      "gulf": "وش لون سيارتي؟", "lev": "شو لون سيارتي؟", "magh": "شنو اللون ديال الطوموبيل ديالي؟",
      "franco": "3arabeyty lonha eh?", "mixed": "my car لونها ايه؟"}),
    ("favorite_soup",
     ("My favourite soup is tomato soup.", ["tomato"]),
     ("حسائي المفضل هو شوربة العدس.", ["العدس"]),
     ("أكتر شوربة بحبها شوربة لسان العصفور.", ["لسان العصفور"]),
     {"en": "Which soup do I like most?", "msa": "ما حسائي المفضل؟", "eg": "انا بحب انهي شوربة أكتر؟",
      "gulf": "وش أكثر شوربة أحبها؟", "lev": "شو أطيب شوربة بحبها؟", "magh": "شنو الحريرة ولا الشربة لي كنبغي كثر؟",
      "franco": "ana ba7eb anhy shorba aktar?", "mixed": "my favourite soup ايه؟"}),
    ("accountant_name",
     ("My accountant is called Nabil.", ["nabil"]),
     ("المحاسب الذي يتولى ضرائبي اسمه ماجد.", ["ماجد"]),
     ("المحاسب بتاعي اسمه أستاذ ممدوح.", ["ممدوح"]),
     {"en": "Who does my taxes?", "msa": "من المحاسب الذي يتولى ضرائبي؟", "eg": "مين المحاسب بتاعي؟",
      "gulf": "مين المحاسب حقي؟", "lev": "مين المحاسب تبعي؟", "magh": "شكون المحاسب ديالي؟",
      "franco": "meen el mo7aseb beta3y?", "mixed": "my accountant اسمه ايه؟"}),
    ("favorite_spice",
     ("The spice I use most is cumin.", ["cumin"]),
     ("أكثر بهار أستخدمه هو الكركم.", ["الكركم"]),
     ("أكتر بهار بحطه في الأكل الشطة.", ["الشطة", "الشطه"]),
     {"en": "Which spice do I use the most?", "msa": "ما البهار الذي أستخدمه أكثر؟", "eg": "انا بحط انهي بهار أكتر؟",
      "gulf": "وش أكثر بهار أستخدمه؟", "lev": "شو أكتر بهار بستعمله؟", "magh": "شنو العطرية لي كنستعمل كثر؟",
      "franco": "ana ba7ot anhy bahar aktar?", "mixed": "the spice اللي بستخدمه أكتر ايه؟"}),
    ("electrician_name",
     ("The electrician I call is named Sherif.", ["sherif"]),
     ("الكهربائي الذي أتصل به اسمه عبد الله.", ["عبد الله", "عبدالله"]),
     ("الكهربائي اللي بكلمه اسمه سيد.", ["سيد"]),
     {"en": "Which electrician do I call?", "msa": "ما اسم الكهربائي الذي أتصل به؟", "eg": "مين الكهربائي اللي بكلمه؟",
      "gulf": "مين الكهربائي اللي أكلمه؟", "lev": "مين الكهربجي اللي بتصل فيه؟", "magh": "شكون الطريسيان لي كنعيط ليه؟",
      "franco": "meen el kahrabay elly bakalemo?", "mixed": "my electrician اسمه ايه؟"}),
    ("radio_station",
     ("I listen to Nogoum FM in the car.", ["nogoum"]),
     ("أستمع إلى إذاعة القرآن الكريم في الصباح.", ["القرآن", "القران"]),
     ("بسمع راديو نايل إف إم وأنا سايق.", ["نايل"]),
     {"en": "Which radio station do I listen to?", "msa": "إلى أي إذاعة أستمع؟", "eg": "انا بسمع انهي راديو؟",
      "gulf": "وش الإذاعة اللي أسمعها؟", "lev": "شو الراديو اللي بسمعه؟", "magh": "شمن راديو كنسمع؟",
      "franco": "ana basma3 anhy radio?", "mixed": "the radio station اللي بسمعها ايه؟"}),
    ("favorite_painter",
     ("My favourite painter is Van Gogh.", ["van gogh"]),
     ("رساميّ المفضل هو بيكاسو.", ["بيكاسو"]),
     ("أكتر رسام بحبه محمود سعيد.", ["محمود سعيد"]),
     {"en": "Who is my favourite painter?", "msa": "من رسامي المفضل؟", "eg": "انا بحب انهي رسام أكتر؟",
      "gulf": "مين أكثر رسام أحبه؟", "lev": "مين أكتر رسام بحبه؟", "magh": "شكون الرسام لي كنبغي كثر؟",
      "franco": "ana ba7eb anhy rassam aktar?", "mixed": "my favourite painter مين؟"}),
    ("my_bank",
     ("I bank with HSBC.", ["hsbc"]),
     ("حسابي البنكي في بنك الراجحي.", ["الراجحي"]),
     ("حسابي في البنك الأهلي.", ["الأهلي", "الاهلي"]),
     {"en": "Which bank is my account with?", "msa": "في أي بنك حسابي؟", "eg": "حسابي في انهي بنك؟",
      "gulf": "حسابي بأي بنك؟", "lev": "حسابي بأي بنك؟", "magh": "الحساب ديالي فشمن بنكة؟",
      "franco": "7esaby fe anhy bank?", "mixed": "my bank account في انهي بنك؟"}),
    ("hiking_spot",
     ("My favourite hiking spot is Wadi Rum.", ["wadi rum"]),
     ("أفضل مكان أتنزه فيه سيرًا هو جبل موسى.", ["جبل موسى"]),
     ("أكتر مكان بحب أتمشى فيه وادي دجلة.", ["وادي دجلة", "وادي دجله"]),
     {"en": "Where do I like to go hiking?", "msa": "أين أحب أن أمارس المشي في الطبيعة؟", "eg": "انا بحب أتمشى فين؟",
      "gulf": "وين أحب أتمشى بالبر؟", "lev": "وين بحب أعمل هايكنغ؟", "magh": "فين كنبغي نتسارى فالطبيعة؟",
      "franco": "ana ba7eb atmasha fein?", "mixed": "my favourite hiking spot فين؟"}),
    ("doorman_name",
     ("The doorman of my building is called Saeed.", ["saeed"]),
     ("حارس العمارة التي أسكن فيها اسمه حامد.", ["حامد"]),
     ("البواب بتاع عمارتنا اسمه عم عبده.", ["عبده"]),
     {"en": "What is my building's doorman called?", "msa": "ما اسم حارس العمارة التي أسكن فيها؟", "eg": "البواب بتاع عمارتنا اسمه ايه؟",
      "gulf": "وش اسم حارس العمارة حقتنا؟", "lev": "شو اسم ناطور البناية تبعنا؟", "magh": "شنو سمية العساس ديال العمارة ديالنا؟",
      "franco": "el bawab beta3 3omaretna esmo eh?", "mixed": "the doorman بتاع عمارتنا اسمه ايه؟"}),
    ("favorite_chocolate",
     ("My favourite chocolate is Toblerone.", ["toblerone"]),
     ("شوكولاتتي المفضلة هي جالاكسي.", ["جالاكسي"]),
     ("أكتر شوكولاتة بحبها كادبوري.", ["كادبوري"]),
     {"en": "Which chocolate do I like best?", "msa": "ما شوكولاتتي المفضلة؟", "eg": "انا بحب انهي شوكولاتة أكتر؟",
      "gulf": "وش أكثر شوكولاتة أحبها؟", "lev": "شو أطيب شوكولا بحبها؟", "magh": "شنو الشكلاط لي كنبغي كثر؟",
      "franco": "ana ba7eb anhy chocolata aktar?", "mixed": "my favourite chocolate ايه؟"}),
    ("tv_channel",
     ("The TV channel I watch most is National Geographic.", ["national geographic"]),
     ("أكثر قناة أشاهدها هي قناة العربية.", ["العربية", "العربيه"]),
     ("أكتر قناة بتفرج عليها قناة الحياة.", ["الحياة", "الحياه"]),
     {"en": "Which TV channel do I watch the most?", "msa": "ما القناة التي أشاهدها أكثر؟", "eg": "انا بتفرج على انهي قناة أكتر؟",
      "gulf": "وش أكثر قناة أتابعها؟", "lev": "شو أكتر قناة بحضرها؟", "magh": "شمن قناة كنتفرج فيها كثر؟",
      "franco": "ana bat2farrag 3ala anhy 2anah aktar?", "mixed": "the TV channel اللي بتفرج عليها أكتر ايه؟"}),
    ("uncle_name",
     ("My uncle on my father's side is called Tarek.", ["tarek"]),
     ("اسم عمي خالد.", ["خالد"]),
     ("خالي اسمه حمدي.", ["حمدي"]),
     {"en": "What is my uncle's name?", "msa": "ما اسم عمي؟", "eg": "خالي اسمه ايه؟",
      "gulf": "وش اسم عمي؟", "lev": "شو اسم عمي؟", "magh": "شنو سمية عمي؟",
      "franco": "5aly esmo eh?", "mixed": "my uncle اسمه ايه؟"}),
    ("favorite_park",
     ("My favourite park is Al-Azhar Park.", ["azhar"]),
     ("حديقتي المفضلة هي حديقة الملك عبد الله.", ["الملك عبد الله", "الملك عبدالله"]),
     ("أكتر جنينة بحب أروحها حديقة الأورمان.", ["الأورمان", "الاورمان"]),
     {"en": "Which park do I like best?", "msa": "ما حديقتي المفضلة؟", "eg": "انا بحب أروح انهي جنينة أكتر؟",
      "gulf": "وش أكثر حديقة أحب أروح لها؟", "lev": "شو أكتر حديقة بحب روح عليها؟", "magh": "شمن جردة كنبغي نمشي ليها كثر؟",
      "franco": "ana ba7eb aro7 anhy gnena aktar?", "mixed": "my favourite park ايه؟"}),
    ("thesis_topic",
     ("My master's thesis was about solar energy.", ["solar"]),
     ("كانت رسالة الماجستير الخاصة بي عن تحلية المياه.", ["تحلية المياه"]),
     ("رسالة الماجستير بتاعتي كانت عن الذكاء الاصطناعي في الطب.", ["الذكاء الاصطناعي"]),
     {"en": "What was my master's thesis about?", "msa": "عن ماذا كانت رسالة الماجستير الخاصة بي؟", "eg": "رسالة الماجستير بتاعتي كانت عن ايه؟",
      "gulf": "رسالة الماجستير حقتي كانت عن وش؟", "lev": "رسالة الماجستير تبعي كانت عن شو؟", "magh": "الرسالة ديال الماستر ديالي كانت على شنو؟",
      "franco": "resalet el magister beta3ty kanet 3an eh?", "mixed": "my master's thesis كانت عن ايه؟"}),
]

# Questions no stored memory answers: retrieval should find nothing strong.
CONTROLS = [
    "How far is the moon from the earth?", "ما هي عاصمة اليابان؟", "ازاي اعمل بيتزا في البيت؟",
    "شو الفرق بين المناخ والطقس؟", "who invented the telephone", "اشرحلي يعني ايه تشفير",
    "وش أكبر دولة في العالم؟", "شنو هي أطول سلسلة جبال فالعالم؟", "ezay a2allel el tawattor?",
    "how many players are on a football team", "اكتبلي دعوة لحفلة عيد ميلاد", "ما هو أصغر كوكب في المجموعة الشمسية؟",
]

PERSONAS = [("Mem EN", "en"), ("Mem MSA", "msa"), ("Mem EG", "eg")]
VARIANTS = ["en", "msa", "eg", "gulf", "lev", "magh", "franco", "mixed"]


def build():
    facts, questions = [], []
    for concept, en, msa, eg, qs in C:
        for (space, lang), (turn, expect) in zip(PERSONAS, (en, msa, eg)):
            facts.append({"id": f"u-{concept}-{lang}", "concept": concept, "space": space, "lang": lang, "turn": turn, "expect": expect})
            for v in VARIANTS:
                questions.append({"id": f"u-{concept}-{lang}-q{v}", "concept": concept, "space": space, "factLang": lang,
                                  "variant": v, "query": qs[v], "expect": expect})
    controls = [{"id": f"u-ctl-{i:02d}-{space.split()[-1].lower()}", "space": space, "query": q}
                for i, q in enumerate(CONTROLS) for space, _ in PERSONAS]
    return {
        "about": "Fourth fresh final memory retrieval set, written 2026-12-05 before the fallback memory search was measured on it; "
                 "generated by testing/evals/memory_retrieval_final4.py. Run once. Concepts disjoint from the dev, held-out, "
                 "first, second and third final sets.",
        "split": "final4",
        "personas": [{"space": s, "lang": l} for s, l in PERSONAS],
        "facts": facts,
        "questions": questions,
        "controls": controls,
    }


if __name__ == "__main__":
    out = os.path.join(os.path.dirname(__file__), "..", "..", "app", "shared", "src", "desktopTest", "resources", "evals",
                       "memory-retrieval-final4.json")
    data = build()
    with open(out, "w", encoding="utf-8") as f:
        json.dump(data, f, ensure_ascii=False, indent=1)
        f.write("\n")
    print(f"{len(data['facts'])} facts, {len(data['questions'])} questions, {len(data['controls'])} controls -> {os.path.normpath(out)}")
