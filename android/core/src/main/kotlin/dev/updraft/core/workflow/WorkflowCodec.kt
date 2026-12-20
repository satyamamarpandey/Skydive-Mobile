package dev.updraft.core.workflow

// Import, export and storage form of a workflow (docs/NATIVE-APPS-SPEC.md 4.11): JSON, validated member by member and re-serialised in canonical form.
// Nothing that is not named by the format survives: unknown members are refused, not ignored, and every line is parsed and written again. The rules
// are those of `WorkflowCodec.swift` on iOS, case by case (`shared/fixtures/workflows/`).

object WorkflowCodec {
    private val TOP_KEYS = setOf("id", "v", "name", "createdAt", "imported", "platform", "inputs", "steps")

    /** The canonical file. */
    fun encode(w: Workflow): String = WorkflowJson.write(json(w))

    private fun json(w: Workflow): JVal = JVal.Obj(
        listOf(
            "id" to JVal.Str(w.id),
            "v" to JVal.Num(WorkflowLimits.FORMAT_VERSION.toDouble()),
            "name" to JVal.Str(w.name),
            "createdAt" to JVal.Num(w.createdAt.toDouble()),
            "imported" to JVal.Bool(w.imported),
            "platform" to JVal.Str(w.platform.id),
            "inputs" to JVal.Arr(w.inputs.map { JVal.Obj(listOf("key" to JVal.Str(it.key), "label" to JVal.Str(it.label))) }),
            "steps" to JVal.Arr(w.steps.map { JVal.Obj(listOf("app" to JVal.Str(it.app), "line" to JVal.Str(it.line))) }),
        ),
    )

    /** Validates a workflow value (from a file or from the app) and returns it with every line in canonical form. */
    fun validate(w: Workflow): WorkflowResult<Workflow> {
        val name = WorkflowText.trimAll(w.name)
        if (name.isEmpty() || name.length > WorkflowLimits.MAX_NAME || !WorkflowText.isClean(name)) return fail(WorkflowError.BadName)
        if (!isValidId(w.id)) return fail(WorkflowError.BadFormat("the id"))
        if (w.createdAt < 0 || w.createdAt >= 10_000_000_000_000L) return fail(WorkflowError.BadFormat("createdAt"))
        if (w.inputs.size > WorkflowLimits.MAX_INPUTS) return fail(WorkflowError.BadInput("at most ${WorkflowLimits.MAX_INPUTS}"))
        val seen = HashSet<String>()
        val inputs = ArrayList<WorkflowInput>()
        for (i in w.inputs) {
            if (!WorkflowLimits.isValidKey(i.key)) {
                return fail(WorkflowError.BadInput("the key \"${i.key.take(24)}\" must be lower-case letters, digits and _, starting with a letter, at most 20"))
            }
            if (!seen.add(i.key)) return fail(WorkflowError.BadInput("the key ${i.key} is used twice"))
            val label = WorkflowText.trimAll(i.label)
            if (label.isEmpty() || label.length > WorkflowLimits.MAX_LABEL || !WorkflowText.isClean(label)) {
                return fail(WorkflowError.BadInput("the label of ${i.key} is empty or too long"))
            }
            inputs.add(WorkflowInput(i.key, label))
        }
        if (w.steps.isEmpty()) return fail(WorkflowError.NoSteps)
        if (w.steps.size > WorkflowLimits.MAX_STEPS) return fail(WorkflowError.TooManySteps)
        val steps = ArrayList<WorkflowStep>()
        for ((n, s) in w.steps.withIndex()) {
            if (!isValidApp(s.app)) return fail(WorkflowError.BadStep(n, "the app name is empty, too long or has characters that cannot be seen"))
            when (val p = StepLine.parse(s.line)) {
                is WorkflowResult.Failed -> return fail(WorkflowError.BadStep(n, p.error.message))
                is WorkflowResult.Ok -> {
                    val parsed = p.value
                    if (parsed is StepLine.Cmd && parsed.command.verb == dev.updraft.core.commands.Verb.TYPE) {
                        for (k in Placeholders.keys(parsed.command.args.text ?: "") ?: emptyList()) {
                            if (k !in seen) return fail(WorkflowError.BadStep(n, WorkflowError.UnknownInput(k).message))
                        }
                    }
                    steps.add(WorkflowStep(s.app, parsed.canonical))
                }
            }
        }
        return ok(w.copy(name = name, inputs = inputs, steps = steps))
    }

    /**
     * An imported file: size, JSON, members, types, then [validate]. The result is marked imported and has a **new id**: a file cannot choose
     * which of the person's workflows it replaces.
     */
    fun decodeImport(text: String, newId: String, nowMs: Long): WorkflowResult<Workflow> {
        if (utf8Size(text) > WorkflowLimits.MAX_FILE_BYTES) return fail(WorkflowError.TooBig)
        val v = try { WorkflowJson.parse(text) } catch (_: JsonError) { return fail(WorkflowError.NotJson) }
        val obj = v as? JVal.Obj ?: return fail(WorkflowError.NotJson)
        for ((k, _) in obj.members) if (k !in TOP_KEYS) return fail(WorkflowError.BadFormat("\"${k.take(24)}\" is not part of the format"))
        if (obj["v"]?.number != WorkflowLimits.FORMAT_VERSION.toDouble()) return fail(WorkflowError.BadFormat("v must be ${WorkflowLimits.FORMAT_VERSION}"))
        val name = obj["name"]?.string ?: return fail(WorkflowError.BadName)
        val platform = obj["platform"]?.string?.let { WorkflowPlatform.of(it) } ?: return fail(WorkflowError.BadFormat("platform must be android or ios"))
        val rawInputs = (obj["inputs"] as? JVal.Arr)?.items
        val rawSteps = (obj["steps"] as? JVal.Arr)?.items
        if (rawInputs == null || rawSteps == null) return fail(WorkflowError.BadFormat("inputs and steps must be lists"))
        if (rawInputs.size > WorkflowLimits.MAX_INPUTS) return fail(WorkflowError.BadInput("at most ${WorkflowLimits.MAX_INPUTS}"))
        if (rawSteps.size > WorkflowLimits.MAX_STEPS) return fail(WorkflowError.TooManySteps)
        val inputs = ArrayList<WorkflowInput>()
        for (r in rawInputs) {
            val o = r as? JVal.Obj
            val k = o?.get("key")?.string
            val l = o?.get("label")?.string
            if (o == null || o.members.map { it.first }.toSet() != setOf("key", "label") || o.members.size != 2 || k == null || l == null) {
                return fail(WorkflowError.BadInput("each input is {key, label}"))
            }
            inputs.add(WorkflowInput(k, l))
        }
        val steps = ArrayList<WorkflowStep>()
        for ((n, r) in rawSteps.withIndex()) {
            val o = r as? JVal.Obj
            val a = o?.get("app")?.string
            val l = o?.get("line")?.string
            if (o == null || o.members.map { it.first }.toSet() != setOf("app", "line") || o.members.size != 2 || a == null || l == null) {
                return fail(WorkflowError.BadStep(n, "each step is {app, line}"))
            }
            steps.add(WorkflowStep(a, l))
        }
        val created = obj["createdAt"]?.number?.takeIf { it.isFinite() && it == Math.rint(it) && it >= 0 && it < 1e13 }?.toLong() ?: nowMs
        return validate(Workflow(newId, name, created, imported = true, platform = platform, inputs = inputs, steps = steps))
    }

    /** Reads one of the app's own files back. Same checks; the id and the imported flag are the file's. */
    fun decodeStored(text: String): WorkflowResult<Workflow> {
        val v = try { WorkflowJson.parse(text) } catch (_: JsonError) { return fail(WorkflowError.NotJson) }
        val obj = v as? JVal.Obj ?: return fail(WorkflowError.NotJson)
        val id = obj["id"]?.string ?: return fail(WorkflowError.NotJson)
        val imported = obj["imported"]?.bool ?: true
        return when (val r = decodeImport(text, id, 0)) {
            is WorkflowResult.Failed -> r
            is WorkflowResult.Ok -> ok(r.value.copy(imported = imported))
        }
    }

    fun isValidId(id: String): Boolean = id.length in 1..40 && id.all { it in 'a'..'z' || it in '0'..'9' || it == '-' }

    fun isValidApp(a: String): Boolean = WorkflowText.isCleanLine(a, WorkflowLimits.MAX_APP) && a == WorkflowText.trimSpaces(a)

    private fun utf8Size(s: String): Int = s.toByteArray(Charsets.UTF_8).size

    // ----- values for a run -----

    /** The inputs the person gave for a run: every declared input, nothing else, each a single clean line. */
    fun checkValues(w: Workflow, values: Map<String, String>): WorkflowResult<Map<String, String>> {
        for (k in values.keys) if (w.inputs.none { it.key == k }) return fail(WorkflowError.UnknownInput(k))
        val out = LinkedHashMap<String, String>()
        for (i in w.inputs) {
            val raw = values[i.key] ?: return fail(WorkflowError.MissingInput(i.label))
            val v = WorkflowText.trimSpaces(raw)
            if (v.isEmpty()) return fail(WorkflowError.MissingInput(i.label))
            if (v.length > WorkflowLimits.MAX_INPUT_VALUE) return fail(WorkflowError.BadInputValue(i.label, "longer than ${WorkflowLimits.MAX_INPUT_VALUE} characters"))
            if (!WorkflowText.isClean(v)) return fail(WorkflowError.BadInputValue(i.label, "it has a line break or a character that cannot be seen"))
            out[i.key] = v
        }
        return ok(out)
    }
}
