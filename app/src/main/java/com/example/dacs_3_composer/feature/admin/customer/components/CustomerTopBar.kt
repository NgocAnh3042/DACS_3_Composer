package com.example.dacs_3_composer.feature.admin.customer.components

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PersonAddAlt1
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.dacs_3_composer.feature.admin.components.AdminBlue
import com.example.dacs_3_composer.feature.admin.components.AdminTopHeader

@Composable
fun CustomerTopBar(
    adminName: String = "Quản trị viên",
    avatarUrl: String = "",
    onAddUserClick: () -> Unit,
    onAvatarClick: () -> Unit = {}
) {
    AdminTopHeader {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = "Quản lý Tài khoản",
                    fontSize = 19.sp,
                    fontWeight = FontWeight.Bold,
                    color = Color.White
                )
                Text(
                    text = "Khách hàng, nhà hàng, tài xế và quản trị viên",
                    fontSize = 12.sp,
                    color = Color.White.copy(alpha = 0.86f)
                )
            }

            Button(
                onClick = onAddUserClick,
                colors = ButtonDefaults.buttonColors(
                    containerColor = Color.White,
                    contentColor = AdminBlue
                ),
                shape = RoundedCornerShape(12.dp),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                modifier = Modifier.heightIn(min = 44.dp)
            ) {
                Icon(Icons.Default.PersonAddAlt1, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text(text = "Thêm mới", fontWeight = FontWeight.Bold, fontSize = 13.sp)
            }
        }
    }
}
