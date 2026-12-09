async ({runtime, scope, workspace, user, assertCurrent, readDefault = true}) => {
    const offered = runtime("PP3M"), flags = runtime("OMIV");
    const expected = JSON.stringify([user, workspace]);
    for (let attempt = 0; attempt < 25; attempt++) {
        assertCurrent();
        const key = scope.get(offered.f), loading = scope.get(flags.i), engine = scope.get(flags.g);
        if (key != null && key !== expected) throw {code: 409};
        if (key === expected && loading === false && engine != null) {
            if (typeof engine.getLayer !== "function" || typeof engine.getFeatureGate !== "function") throw {code: 415};
            const layer = engine.getLayer("2590740961");
            if (typeof layer?.get !== "function") throw {code: 415};
            const structure = scope.get(runtime("SPnB").n)?.accountStructure;
            const available = ["personal", "workspace"].includes(structure) &&
                engine.getFeatureGate("2958953032")?.value === true && layer.get("enabled", false) === true;
            let personalized = false;
            if (available && readDefault) {
                const saved = runtime("kpIY").k("chatgpt-temporary-chat-personalization-v1", {});
                if (!saved || typeof saved !== "object" || Array.isArray(saved)) throw {code: 415};
                const preference = Object.hasOwn(saved, expected) ? saved[expected] : undefined;
                if (preference != null && typeof preference !== "boolean") throw {code: 415};
                personalized = preference ?? (layer.get("default_personalized", false) === true);
            }
            assertCurrent();
            return {personalization_available: available, default_personalized: personalized};
        }
        await new Promise(resolve => setTimeout(resolve, 500));
    }
    throw {code: 503};
}
