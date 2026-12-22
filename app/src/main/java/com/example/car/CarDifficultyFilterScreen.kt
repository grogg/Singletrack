package com.example.car

import androidx.car.app.CarContext
import androidx.car.app.Screen
import androidx.car.app.constraints.ConstraintManager
import androidx.car.app.model.Action
import androidx.car.app.model.ItemList
import androidx.car.app.model.ListTemplate
import androidx.car.app.model.Row
import androidx.car.app.model.Template
import com.example.R
import com.example.car.CarTemplateHelpers.setCompatHeader
import com.example.domain.model.Trail
import com.example.domain.model.TrailDifficulty

class CarDifficultyFilterScreen(
    carContext: CarContext,
    private val trails: List<Trail>,
    private val selectedDifficulty: TrailDifficulty?,
    private val onDifficultySelected: (TrailDifficulty?) -> Unit
) : Screen(carContext) {

    override fun onGetTemplate(): Template {
        val validTrails = trails.filter {
            CarTemplateHelpers.isValidCoordinate(it.centerLat, it.centerLon)
        }
        val countsByDifficulty = validTrails.groupingBy { it.difficulty }.eachCount()
        val includeUnrated = (countsByDifficulty[TrailDifficulty.UNRATED] ?: 0) > 0 ||
            selectedDifficulty == TrailDifficulty.UNRATED

        val options: List<TrailDifficulty?> = buildList {
            add(null)
            add(TrailDifficulty.EASY)
            add(TrailDifficulty.INTERMEDIATE)
            add(TrailDifficulty.ADVANCED)
            add(TrailDifficulty.EXPERT)
            if (includeUnrated) {
                add(TrailDifficulty.UNRATED)
            }
        }

        val maxItems = CarTemplateHelpers.resolveContentLimit(
            carContext,
            ConstraintManager.CONTENT_LIMIT_TYPE_LIST
        )
        val listBuilder = ItemList.Builder()
        options.take(maxItems).forEach { difficulty ->
            val isSelected = difficulty == selectedDifficulty
            val count = if (difficulty == null) {
                validTrails.size
            } else {
                countsByDifficulty[difficulty] ?: 0
            }
            val baseTitle = if (difficulty == null) {
                carContext.getString(R.string.car_difficulty_all)
            } else {
                "${difficulty.label} (${difficulty.shortLabel})"
            }
            val title = if (isSelected) "✓ $baseTitle" else baseTitle
            val countLabel = if (count == 1) "1 trail" else "$count trails"
            val subtitle = if (isSelected) {
                carContext.getString(R.string.car_difficulty_active_summary, countLabel)
            } else {
                countLabel
            }

            listBuilder.addItem(
                Row.Builder()
                    .setTitle(title)
                    .addText(subtitle)
                    .setOnClickListener {
                        onDifficultySelected(difficulty)
                        runCatching { screenManager.pop() }
                    }
                    .build()
            )
        }

        return ListTemplate.Builder()
            .setCompatHeader(
                carContext,
                carContext.getString(R.string.car_title_filter_difficulty),
                Action.BACK
            )
            .setSingleList(listBuilder.build())
            .build()
    }
}
