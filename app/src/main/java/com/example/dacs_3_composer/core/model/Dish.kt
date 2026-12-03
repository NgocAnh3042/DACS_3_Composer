package com.example.dacs_3_composer.core.model

import androidx.compose.runtime.Immutable

@Immutable
data class Dish(
    val id: String = "",
    val name: String = "",
    val price: Double = 0.0,
    val imageUrl: String = "",
    val category: String = "Tất cả",
    val description: String = "",
    val available: Boolean = true,
    val pausedUntil: String? = null,
    val isHidden: Boolean = false,
    val sortOrder: Int = 0,
    val restaurantId: String = "",
    val restaurantName: String = "",
    val restaurantOpen: Boolean = true,
    val hasRequiredOptions: Boolean = false,
    val stockQuantity: Int? = null,
    val prepMinutes: Int? = null,
    val ratingAvg: Double = 0.0,
    val ratingCount: Int = 0,
    val optionGroups: List<DishOptionGroup> = emptyList()
)
