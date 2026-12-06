#!/usr/bin/env python3
"""Fifth fresh final memory retrieval set (written 2026-12-05, before the per-variety search terms are measured on it).

The fourth final set (memory_retrieval_final4.py) was run once as evidence (run 47559728002, Arabic recall@5 81.3%) and
then studied: its misses led to asking the extractor for search terms in each Arabic variety. That change is tuned on
the dev and fourth final sets only. This set is the evidence for it: written before any run of that change on it,
never used to tune anything, and run once by the live `memory-retrieval-live-final5` suite. Its concepts appear in
none of the dev, held-out, first, second, third and fourth final sets.

Each concept has one fact per persona space, written in that persona's language (English, Modern Standard Arabic,
Egyptian Arabic), with a different value per space. Each fact is asked about in eight variants: English, MSA,
Egyptian, Gulf, Levantine, Maghrebi, Franco-Arabic and Arabic-English code-switching. `expect` lists strings any one of
which identifies the right memory (checked against its display text and value, normalized). Synthetic; no real
personal data.

Writes app/shared/src/desktopTest/resources/evals/memory-retrieval-final5.json.
"""

import json
import os

C = [
    ("plumber_name",
     ("The plumber I use is called Karim.", ["karim"]),
     ("السبّاك الذي أستعين به اسمه يوسف.", ["يوسف"]),
     ("السباك اللي بجيبه اسمه عم سعيد.", ["سعيد"]),
     {"en": "What's my plumber's name?", "msa": "ما اسم السبّاك الذي أستعين به؟", "eg": "السباك بتاعي اسمه ايه؟",
      "gulf": "وش اسم السبّاك حقي؟", "lev": "شو اسم السنكري تبعي؟", "magh": "شنو سمية البلومبي ديالي؟",
      "franco": "el sabbak beta3y esmo eh?", "mixed": "my plumber اسمه ايه؟"}),
    ("favorite_ice_cream",
     ("My favourite ice cream flavour is pistachio.", ["pistachio"]),
     ("نكهة المثلجات المفضلة لدي هي الفانيليا.", ["الفانيليا", "الفانيلا"]),
     ("أكتر طعم آيس كريم بحبه المانجا.", ["المانجا", "مانجا"]),
     {"en": "Which ice cream flavour do I like most?", "msa": "ما نكهة المثلجات المفضلة لدي؟", "eg": "انا بحب انهي طعم آيس كريم؟",
      "gulf": "وش أحب نكهة آيس كريم؟", "lev": "شو أطيب طعمة بوظة بحبها؟", "magh": "شنو البارد لي كنبغي كثر؟",
      "franco": "ana ba7eb anhy ta3m ice cream?", "mixed": "my favourite ice cream flavour ايه؟"}),
    ("yoga_day",
     ("I do yoga every Monday morning.", ["monday"]),
     ("أمارس اليوغا كل يوم أربعاء.", ["الأربعاء", "الاربعاء"]),
     ("بعمل يوجا كل يوم سبت.", ["السبت"]),
     {"en": "Which day do I do yoga?", "msa": "في أي يوم أمارس اليوغا؟", "eg": "انا بعمل يوجا يوم ايه؟",
      "gulf": "أي يوم أسوي يوغا؟", "lev": "أي يوم بعمل يوغا؟", "magh": "شمن نهار كندير اليوغا؟",
      "franco": "ana ba3mel yoga yom eh?", "mixed": "my yoga day امتى؟"}),
    ("sweets_shop",
     ("I buy desserts from Hallab sweets.", ["hallab"]),
     ("أشتري الحلويات من محل حلويات السلطان.", ["السلطان"]),
     ("بجيب الحلويات من العبد.", ["العبد"]),
     {"en": "Where do I buy my sweets?", "msa": "من أي محل أشتري الحلويات؟", "eg": "انا بجيب الحلويات منين؟",
      "gulf": "من وين أشتري الحلا؟", "lev": "من وين بشتري الحلو؟", "magh": "منين كنشري الحلوة؟",
      "franco": "ana bageeb el 7alawyat mnein?", "mixed": "the sweets shop اللي بشتري منه ايه؟"}),
    ("favorite_vegetable",
     ("My favourite vegetable is broccoli.", ["broccoli"]),
     ("خضاري المفضل هو الباذنجان.", ["الباذنجان"]),
     ("أكتر خضار بحبه الكوسة.", ["الكوسة", "الكوسه"]),
     {"en": "What vegetable do I like best?", "msa": "ما الخضار المفضل لدي؟", "eg": "انا بحب انهي خضار أكتر؟",
      "gulf": "وش أكثر خضار أحبه؟", "lev": "شو الخضرة اللي بحبها أكتر شي؟", "magh": "شنو الخضرة لي كنبغي كثر؟",
      "franco": "ana ba7eb anhy 5odar aktar?", "mixed": "my favourite vegetable ايه؟"}),
    ("headphones_brand",
     ("My headphones are made by Sony.", ["sony"]),
     ("سماعاتي من نوع بوز.", ["بوز"]),
     ("السماعات بتاعتي ماركة جابرا.", ["جابرا"]),
     {"en": "What brand are my headphones?", "msa": "ما نوع سماعاتي؟", "eg": "السماعات بتاعتي ماركة ايه؟",
      "gulf": "سماعاتي وش ماركتها؟", "lev": "السماعات تبعي شو ماركتها؟", "magh": "الكاسك ديالي شنو الماركة ديالو؟",
      "franco": "el sama3at beta3ty marka eh?", "mixed": "my headphones ماركة ايه؟"}),
    ("favorite_cinema",
     ("My favourite cinema is the Zawya cinema.", ["zawya"]),
     ("دار السينما المفضلة لدي هي سينما النهضة.", ["النهضة", "النهضه"]),
     ("أكتر سينما بحب أروحها سينما رينيسانس.", ["رينيسانس"]),
     {"en": "Which cinema do I like going to?", "msa": "ما دار السينما المفضلة لدي؟", "eg": "انا بحب أروح انهي سينما؟",
      "gulf": "وش أكثر سينما أحب أروح لها؟", "lev": "أي سينما بحب روح عليها؟", "magh": "شمن سينما كنبغي نمشي ليها؟",
      "franco": "ana ba7eb aro7 anhy cinema?", "mixed": "my favourite cinema هي انهي؟"}),
    ("driving_instructor",
     ("My driving instructor was a man named Walid.", ["walid"]),
     ("مدرب القيادة الذي علمني اسمه طارق.", ["طارق"]),
     ("مدرب السواقة اللي علمني اسمه ماهر.", ["ماهر"]),
     {"en": "Who taught me to drive?", "msa": "من مدرب القيادة الذي علمني؟", "eg": "مين اللي علمني السواقة؟",
      "gulf": "مين المدرب اللي علمني السواقة؟", "lev": "مين الأستاذ اللي علمني سواقة؟", "magh": "شكون لي علمني نسوق؟",
      "franco": "meen elly 3allemny el sewa2a?", "mixed": "my driving instructor كان اسمه ايه؟"}),
    ("favorite_cheese",
     ("My favourite cheese is cheddar.", ["cheddar"]),
     ("جبني المفضل هو الجبن العكاوي.", ["العكاوي", "عكاوي"]),
     ("أكتر جبنة بحبها الجبنة الرومي.", ["الرومي"]),
     {"en": "Which cheese do I like most?", "msa": "ما الجبن المفضل لدي؟", "eg": "انا بحب انهي جبنة أكتر؟",
      "gulf": "وش أكثر جبن أحبه؟", "lev": "شو الجبنة اللي بحبها أكتر شي؟", "magh": "شنو الفرماج لي كنبغي كثر؟",
      "franco": "ana ba7eb anhy gebna aktar?", "mixed": "my favourite cheese ايه؟"}),
    ("tennis_partner",
     ("I play tennis with my friend Omar.", ["omar"]),
     ("ألعب التنس مع صديقي فيصل.", ["فيصل"]),
     ("بلعب تنس مع صاحبي شريف.", ["شريف"]),
     {"en": "Who do I play tennis with?", "msa": "مع من ألعب التنس؟", "eg": "انا بلعب تنس مع مين؟",
      "gulf": "مع مين ألعب تنس؟", "lev": "مع مين بلعب تنس؟", "magh": "مع من كنلعب التنس؟",
      "franco": "ana bal3ab tennis ma3 meen?", "mixed": "my tennis partner مين؟"}),
    ("favorite_snack",
     ("My go-to snack is salted almonds.", ["almonds"]),
     ("وجبتي الخفيفة المفضلة هي الفستق الحلبي.", ["الفستق", "فستق"]),
     ("أكتر تسالي بحبها اللب السوري.", ["اللب"]),
     {"en": "What snack do I usually eat?", "msa": "ما وجبتي الخفيفة المفضلة؟", "eg": "انا بحب أتسلى بإيه؟",
      "gulf": "وش أحب أكل بين الوجبات؟", "lev": "شو بحب اتسلى فيه؟", "magh": "شنو كنبغي ناكل بين الماكلات؟",
      "franco": "ana ba7eb atsalla b eh?", "mixed": "my favourite snack ايه؟"}),
    ("favorite_hotel",
     ("My favourite hotel is the Old Cataract in Aswan.", ["cataract"]),
     ("فندقي المفضل هو فندق الريتز.", ["الريتز"]),
     ("أكتر فندق بحب أنزل فيه مينا هاوس.", ["مينا هاوس"]),
     {"en": "Which hotel do I like staying at?", "msa": "ما فندقي المفضل؟", "eg": "انا بحب أنزل في انهي فندق؟",
      "gulf": "وش أكثر فندق أحب أسكن فيه؟", "lev": "بأي أوتيل بحب انزل؟", "magh": "فشمن أوطيل كنبغي نبات؟",
      "franco": "ana ba7eb anzel fe anhy fondo2?", "mixed": "my favourite hotel هو انهي؟"}),
    ("carpenter_name",
     ("My carpenter's name is Adel.", ["adel"]),
     ("النجار الذي صنع أثاثي اسمه منصور.", ["منصور"]),
     ("النجار بتاعي اسمه الأسطى حسن.", ["حسن"]),
     {"en": "What is my carpenter called?", "msa": "ما اسم النجار الذي صنع أثاثي؟", "eg": "النجار بتاعي اسمه ايه؟",
      "gulf": "وش اسم النجار حقي؟", "lev": "شو اسم النجار تبعي؟", "magh": "شنو سمية النجار ديالي؟",
      "franco": "el naggar beta3y esmo eh?", "mixed": "my carpenter اسمه ايه؟"}),
    ("bookstore",
     ("I buy my books at Diwan bookstore.", ["diwan"]),
     ("أشتري كتبي من مكتبة جرير.", ["جرير"]),
     ("بشتري الكتب من مكتبة الشروق.", ["الشروق"]),
     {"en": "Which bookshop do I buy books from?", "msa": "من أي مكتبة أشتري كتبي؟", "eg": "انا بشتري الكتب منين؟",
      "gulf": "من وين أشتري كتبي؟", "lev": "من أي مكتبة بشتري الكتب؟", "magh": "منين كنشري الكتوبة ديالي؟",
      "franco": "ana bashtery el kotob mnein?", "mixed": "the bookstore اللي بشتري منها ايه؟"}),
    ("nanny_name",
     ("Our nanny is called Grace.", ["grace"]),
     ("مربية أطفالنا اسمها مريم.", ["مريم"]),
     ("الدادة بتاعة العيال اسمها أم أحمد.", ["أم أحمد", "ام احمد"]),
     {"en": "What's our nanny's name?", "msa": "ما اسم مربية أطفالنا؟", "eg": "الدادة اسمها ايه؟",
      "gulf": "وش اسم المربية حقت العيال؟", "lev": "شو اسم المربية تبع الولاد؟", "magh": "شنو سمية المربية ديال الدراري؟",
      "franco": "el dada esmaha eh?", "mixed": "our nanny اسمها ايه؟"}),
    ("favorite_salad",
     ("My favourite salad is Caesar salad.", ["caesar"]),
     ("سلطتي المفضلة هي التبولة.", ["التبولة", "تبولة"]),
     ("أكتر سلطة بحبها الفتوش.", ["الفتوش", "فتوش"]),
     {"en": "What's my favourite salad?", "msa": "ما سلطتي المفضلة؟", "eg": "انا بحب انهي سلطة أكتر؟",
      "gulf": "وش أكثر سلطة أحبها؟", "lev": "شو أطيب سلطة بحبها؟", "magh": "شنو الشلاضة لي كنبغي كثر؟",
      "franco": "ana ba7eb anhy salata aktar?", "mixed": "my favourite salad ايه؟"}),
    ("favorite_stadium",
     ("My favourite stadium is Anfield.", ["anfield"]),
     ("ملعبي المفضل هو استاد القاهرة.", ["استاد القاهرة", "القاهرة"]),
     ("أكتر استاد بحب أتفرج فيه ماتش برج العرب.", ["برج العرب"]),
     {"en": "Which stadium do I like most?", "msa": "ما ملعبي المفضل؟", "eg": "انا بحب أتفرج على الماتش في انهي استاد؟",
      "gulf": "وش أكثر ملعب أحبه؟", "lev": "أي ملعب بحبه أكتر شي؟", "magh": "شمن تيران كنبغي كثر؟",
      "franco": "ana ba7eb anhy stad aktar?", "mixed": "my favourite stadium هو انهي؟"}),
    ("laundry_name",
     ("I take my clothes to Clean Express laundry.", ["clean express"]),
     ("أرسل ملابسي إلى مغسلة النجمة.", ["النجمة", "النجمه"]),
     ("بودي الهدوم للمكوجي عم فتحي.", ["فتحي"]),
     {"en": "Where do I get my laundry done?", "msa": "إلى أي مغسلة أرسل ملابسي؟", "eg": "انا بودي الهدوم لمين؟",
      "gulf": "وين أودي ثيابي للمغسلة؟", "lev": "لوين بودّي تيابي ع المصبغة؟", "magh": "فين كنعطي الحوايج ديالي للصبين؟",
      "franco": "ana bawaddy el hedoom l meen?", "mixed": "my laundry place فين؟"}),
    ("favorite_airline",
     ("My favourite airline is Emirates.", ["emirates"]),
     ("شركة الطيران المفضلة لدي هي الخطوط السعودية.", ["السعودية", "السعوديه"]),
     ("أكتر شركة طيران بحب أسافر عليها مصر للطيران.", ["مصر للطيران"]),
     {"en": "Which airline do I prefer?", "msa": "ما شركة الطيران المفضلة لدي؟", "eg": "انا بحب أسافر على انهي شركة طيران؟",
      "gulf": "وش أكثر طيران أحب أسافر عليه؟", "lev": "مع أي شركة طيران بحب سافر؟", "magh": "مع شمن شركة ديال الطيارات كنبغي نسافر؟",
      "franco": "ana ba7eb asafer 3ala anhy shereket tayaran?", "mixed": "my favourite airline هي انهي؟"}),
    ("favorite_sandwich",
     ("My favourite sandwich is a club sandwich.", ["club"]),
     ("شطيرتي المفضلة هي شطيرة الحلوم.", ["الحلوم", "حلوم"]),
     ("أكتر ساندوتش بحبه الكبدة الإسكندراني.", ["الكبدة", "كبدة"]),
     {"en": "What's my favourite sandwich?", "msa": "ما شطيرتي المفضلة؟", "eg": "انا بحب انهي ساندوتش أكتر؟",
      "gulf": "وش أكثر ساندويتش أحبه؟", "lev": "شو أطيب سندويشة بحبها؟", "magh": "شنو الكاسكروط لي كنبغي كثر؟",
      "franco": "ana ba7eb anhy sandwich aktar?", "mixed": "my favourite sandwich ايه؟"}),
]

# Questions no stored memory answers: retrieval should find nothing strong.
CONTROLS = [
    "What is the boiling point of water?", "ما هي أكبر قارة في العالم؟", "ازاي اغير زيت العربية؟",
    "شو يعني ذكاء اصطناعي؟", "who painted the Mona Lisa", "اشرحلي ازاي البنوك بتشتغل",
    "وش أطول نهر في العالم؟", "شنو هي أكبر مدينة فالمغرب؟", "ezay a3mel kahk el 3eid?",
    "how long does it take to fly to London", "اكتبلي رسالة شكر لمديري", "ما عدد أيام السنة الكبيسة؟",
]

PERSONAS = [("Mem EN", "en"), ("Mem MSA", "msa"), ("Mem EG", "eg")]
VARIANTS = ["en", "msa", "eg", "gulf", "lev", "magh", "franco", "mixed"]


def build():
    facts, questions = [], []
    for concept, en, msa, eg, qs in C:
        for (space, lang), (turn, expect) in zip(PERSONAS, (en, msa, eg)):
            facts.append({"id": f"v-{concept}-{lang}", "concept": concept, "space": space, "lang": lang, "turn": turn, "expect": expect})
            for v in VARIANTS:
                questions.append({"id": f"v-{concept}-{lang}-q{v}", "concept": concept, "space": space, "factLang": lang,
                                  "variant": v, "query": qs[v], "expect": expect})
    controls = [{"id": f"v-ctl-{i:02d}-{space.split()[-1].lower()}", "space": space, "query": q}
                for i, q in enumerate(CONTROLS) for space, _ in PERSONAS]
    return {
        "about": "Fifth fresh final memory retrieval set, written 2026-12-05 before the per-variety search terms were measured on it; "
                 "generated by testing/evals/memory_retrieval_final5.py. Run once. Concepts disjoint from the dev, held-out, "
                 "first, second, third and fourth final sets.",
        "split": "final5",
        "personas": [{"space": s, "lang": l} for s, l in PERSONAS],
        "facts": facts,
        "questions": questions,
        "controls": controls,
    }


if __name__ == "__main__":
    out = os.path.join(os.path.dirname(__file__), "..", "..", "app", "shared", "src", "desktopTest", "resources", "evals",
                       "memory-retrieval-final5.json")
    data = build()
    with open(out, "w", encoding="utf-8") as f:
        json.dump(data, f, ensure_ascii=False, indent=1)
        f.write("\n")
    print(f"{len(data['facts'])} facts, {len(data['questions'])} questions, {len(data['controls'])} controls -> {os.path.normpath(out)}")
