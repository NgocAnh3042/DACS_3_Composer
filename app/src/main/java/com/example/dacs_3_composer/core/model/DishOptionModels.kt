package com.example.dacs_3_composer.core.model

import androidx.compose.runtime.Immutable

@Immutable
data class SelectedDishOption(
    val optionId: String = "",
    val name: String = "",
    val extraPrice: Double = 0.0
)

@Immutable
data class DishOption(
    val id: String = "",
    val groupId: String = "",
    val name: String = "",
    val extraPrice: Double = 0.0,
    val available: Boolean = true,
    val sortOrder: Int = 0
)

@Immutable
data class DishOptionGroup(
    val id: String = "",
    val name: String = "",
    val minSelect: Int = 0,
    val maxSelect: Int = 1,
    val required: Boolean = false,
    val sortOrder: Int = 0,
    val options: List<DishOption> = emptyList()
)
